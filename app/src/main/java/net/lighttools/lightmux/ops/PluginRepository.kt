package net.lighttools.lightmux.ops

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.lighttools.lightmux.sftp.SafTree
import java.io.File
import java.io.IOException

/** 插件从哪来。目录导入记住 tree URI，「重新加载」靠它实现开发时的热更新。 */
sealed interface PluginSource {
    data object Builtin : PluginSource
    data class Imported(val kind: String, val uri: String?, val importedAt: Long) : PluginSource

    companion object {
        const val ZIP = "zip"
        const val FOLDER = "folder"
        const val TEXT = "text"
    }
}

data class InstalledPlugin(
    val plugin: OpsPlugin,
    val source: PluginSource,
    val warnings: List<String>,
    /** 导入的插件与内置插件同 id 时，导入版覆盖内置版；删掉导入版即恢复内置。 */
    val overridesBuiltin: Boolean,
)

/** 落盘后无法再解析的导入插件（比如 App 升级改了校验规则），列出来让用户删或重导，不静默消失。 */
data class BrokenPlugin(val dirName: String, val issues: List<PluginIssue>)

sealed interface ImportResult {
    data class Ok(val plugin: OpsPlugin, val replacedVersion: String?, val skipped: List<String>) : ImportResult
    data class Invalid(val issues: List<PluginIssue>) : ImportResult
    data class Failed(val message: String) : ImportResult
}

/**
 * 插件库：内置插件（assets）+ 企业自建导入的插件（filesDir）。活在 Application 作用域。
 *
 * 导入的插件**原样存文件**（plugin.json + 其余文件），不存解析后的结构：
 * 规范升级、解析逻辑修 bug 之后，重新读一遍就能用上新规则。
 */
class PluginRepository(private val context: Context) {

    private val root = File(context.filesDir, "ops/plugins")
    private val mutex = Mutex()

    private val _installed = MutableStateFlow<List<InstalledPlugin>>(emptyList())
    val installed: StateFlow<List<InstalledPlugin>> = _installed.asStateFlow()

    private val _broken = MutableStateFlow<List<BrokenPlugin>>(emptyList())
    val broken: StateFlow<List<BrokenPlugin>> = _broken.asStateFlow()

    @Volatile
    private var loaded = false

    /** 随插件下发到远端的函数库。 */
    val lmLib: String by lazy { asset("ops/lm.sh") }

    /** 一键开发提示词。 */
    val devPrompt: String by lazy { asset("ops/dev-prompt.md") }

    private fun asset(path: String): String =
        context.assets.open(path).use { String(it.readBytes(), Charsets.UTF_8) }

    suspend fun ensureLoaded() {
        if (!loaded) reload()
    }

    fun find(id: String): OpsPlugin? = _installed.value.firstOrNull { it.plugin.id == id }?.plugin

    suspend fun reload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val builtins = BUILTIN_IDS.mapNotNull { id ->
                runCatching { loadBuiltin(id) }.onFailure { Log.e(TAG, "builtin $id failed", it) }.getOrNull()
            }
            val imported = mutableListOf<InstalledPlugin>()
            val broken = mutableListOf<BrokenPlugin>()
            root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { dir ->
                when (val r = readDir(dir)) {
                    is ParseOutcome.Ok -> imported += InstalledPlugin(
                        plugin = r.plugin,
                        source = readSource(dir),
                        warnings = r.warnings.map { "${it.path}: ${it.message}" },
                        overridesBuiltin = builtins.any { it.plugin.id == r.plugin.id },
                    )
                    is ParseOutcome.Invalid -> broken += BrokenPlugin(dir.name, r.issues)
                }
            }
            val importedIds = imported.map { it.plugin.id }.toSet()
            _installed.value = imported + builtins.filter { it.plugin.id !in importedIds }
            _broken.value = broken
            loaded = true
        }
    }

    private fun loadBuiltin(id: String): InstalledPlugin {
        val base = "ops/plugins/$id"
        val files = LinkedHashMap<String, String>()
        fun walk(dir: String, rel: String) {
            val names = context.assets.list(dir).orEmpty()
            names.forEach { name ->
                val path = "$dir/$name"
                val childRel = if (rel.isEmpty()) name else "$rel/$name"
                // assets 没有「是不是目录」的 API，list 出东西来的就是目录
                if (context.assets.list(path).orEmpty().isNotEmpty()) walk(path, childRel)
                else files[childRel] = asset(path)
            }
        }
        walk(base, "")
        val manifest = files.remove(PluginParser.MANIFEST) ?: throw IOException("builtin $id has no manifest")
        return when (val r = PluginParser.parse(manifest, files)) {
            is ParseOutcome.Ok -> InstalledPlugin(r.plugin, PluginSource.Builtin, emptyList(), overridesBuiltin = false)
            // 内置插件解析失败是我们自己的 bug，BuiltinPluginTest 应该已经拦住了
            is ParseOutcome.Invalid -> throw IOException("builtin $id invalid: ${r.issues}")
        }
    }

    private fun readDir(dir: File): ParseOutcome {
        val raw = LinkedHashMap<String, ByteArray>()
        dir.walkTopDown().filter { it.isFile && it.name != SOURCE_FILE }.forEach { f ->
            raw[f.relativeTo(dir).invariantSeparatorsPath] = f.readBytes()
        }
        val pkg = runCatching { PluginPackage.normalize(raw) }
            .getOrElse { return ParseOutcome.Invalid(listOf(PluginIssue(dir.name, it.message ?: "读取失败"))) }
        return PluginParser.parse(pkg.manifest, pkg.files)
    }

    private fun readSource(dir: File): PluginSource.Imported {
        val f = File(dir, SOURCE_FILE)
        val obj = runCatching { Json.parseObject(f.readText()) }.getOrNull()
        return PluginSource.Imported(
            kind = obj?.str("kind") ?: PluginSource.ZIP,
            uri = obj?.str("uri"),
            importedAt = obj?.long("importedAt") ?: f.lastModified(),
        )
    }

    // ---- 导入 ----------------------------------------------------------------

    suspend fun importZip(uri: Uri): ImportResult = importRaw(PluginSource.ZIP, null) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = input.readBytes()
            if (buf.size > PluginPackage.MAX_RAW_BYTES) throw PluginPackage.PackageException("压缩包超过 ${PluginPackage.MAX_RAW_BYTES / 1024 / 1024}MB")
            buf
        } ?: throw IOException("无法读取所选文件")
        // 允许直接选一个 plugin.json（单文件插件存成了文件）
        if (bytes.isNotEmpty() && bytes[0] != 'P'.code.toByte()) mapOf(PluginParser.MANIFEST to bytes)
        else PluginPackage.unzip(bytes)
    }

    /**
     * 目录导入。顺手申请持久授权：下次「重新加载」不用再选一遍目录——
     * 这就是开发时的热更新：电脑上改完同步到手机目录（或网盘目录），点一下就生效。
     */
    suspend fun importFolder(treeUri: Uri): ImportResult {
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return importRaw(PluginSource.FOLDER, treeUri.toString()) {
            val tree = SafTree.walk(context.contentResolver, treeUri) {}
            tree.files.associate { f -> f.path to f.source.open().use { it.readBytes() } }
        }
    }

    /** 从剪贴板导入单文件插件（AI 生成后直接复制过来）。 */
    suspend fun importText(text: String): ImportResult = importRaw(PluginSource.TEXT, null) {
        mapOf(PluginParser.MANIFEST to text.trim().removeSurrounding("```json", "```").removeSurrounding("```").trim().toByteArray())
    }

    /** 目录插件的热更新：从记住的目录再导一次。 */
    suspend fun reimport(id: String): ImportResult {
        val src = _installed.value.firstOrNull { it.plugin.id == id }?.source as? PluginSource.Imported
        val uri = src?.uri ?: return ImportResult.Failed("这个插件不是从目录导入的，无法重新加载")
        return importFolder(Uri.parse(uri))
    }

    private suspend fun importRaw(kind: String, uri: String?, read: suspend () -> Map<String, ByteArray>): ImportResult =
        withContext(Dispatchers.IO) {
            val normalized = try {
                PluginPackage.normalize(read())
            } catch (e: Exception) {
                return@withContext ImportResult.Failed(e.message ?: e.javaClass.simpleName)
            }
            when (val r = PluginParser.parse(normalized.manifest, normalized.files)) {
                is ParseOutcome.Invalid -> ImportResult.Invalid(r.issues)
                is ParseOutcome.Ok -> {
                    val previous = find(r.plugin.id)?.version
                    mutex.withLock { write(r.plugin, normalized, kind, uri) }
                    reload()
                    ImportResult.Ok(r.plugin, previous, normalized.skipped)
                }
            }
        }

    /** 先写临时目录再换名：写到一半失败不会把旧版本弄坏。 */
    private fun write(plugin: OpsPlugin, pkg: PluginPackage.Normalized, kind: String, uri: String?) {
        root.mkdirs()
        val target = File(root, plugin.id)
        val tmp = File(root, ".${plugin.id}.tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        File(tmp, PluginParser.MANIFEST).writeText(pkg.manifest)
        pkg.files.forEach { (path, content) ->
            val f = File(tmp, path)
            // PluginParser 已经挡过路径，这里再兜一次：写到插件目录外面的后果太重
            if (!f.canonicalPath.startsWith(tmp.canonicalPath + File.separator)) throw IOException("bad path $path")
            f.parentFile?.mkdirs()
            f.writeText(content)
        }
        File(tmp, SOURCE_FILE).writeText(
            Json.stringify(mapOf("kind" to kind, "uri" to uri, "importedAt" to System.currentTimeMillis()))
        )
        target.deleteRecursively()
        if (!tmp.renameTo(target)) throw IOException("rename failed")
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock { File(root, id).deleteRecursively() }
        reload()
    }

    suspend fun deleteBroken(dirName: String) = withContext(Dispatchers.IO) {
        mutex.withLock { File(root, dirName).deleteRecursively() }
        reload()
    }

    companion object {
        private const val TAG = "PluginRepository"
        private const val SOURCE_FILE = ".lightmux-source.json"
        /** 内置插件。新增内置插件：放到 assets/ops/plugins/<id>/，再在这里登记。 */
        val BUILTIN_IDS = listOf("docker")
    }
}
