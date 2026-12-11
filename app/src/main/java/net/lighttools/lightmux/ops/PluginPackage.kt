package net.lighttools.lightmux.ops

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * 把「一堆文件」规整成一个插件包：找清单、去掉外层目录、丢掉杂物、确认都是文本。
 *
 * 压缩包、目录、服务器目录三种导入方式都先变成「相对路径 → 字节」再走这里，
 * 规则只有一份。纯逻辑，可单测。
 */
object PluginPackage {

    /** 规整结果：清单原文 + 其余文本文件 + 被跳过的文件说明。 */
    data class Normalized(val manifest: String, val files: Map<String, String>, val skipped: List<String>)

    class PackageException(message: String) : IOException(message)

    const val MAX_ENTRIES = 500
    const val MAX_RAW_BYTES = 8 * 1024 * 1024

    /** 打包工具和系统顺手塞进来的东西，不是插件的一部分。 */
    private fun isJunk(path: String): Boolean {
        val parts = path.split('/')
        return parts.any { it.startsWith(".") || it == "__MACOSX" || it == "node_modules" } ||
            parts.last() in setOf("Thumbs.db", "desktop.ini")
    }

    fun normalize(raw: Map<String, ByteArray>): Normalized {
        val entries = raw.filterKeys { !isJunk(it.trimStart('/')) }.mapKeys { it.key.trimStart('/') }
        // 允许清单不在根上：「把整个文件夹压缩」得到的 zip 外面多套一层目录，这是最常见的打包方式
        val manifestPath = entries.keys.filter { it == PluginParser.MANIFEST || it.endsWith("/" + PluginParser.MANIFEST) }
            .minByOrNull { it.count { c -> c == '/' } }
            ?: throw PackageException("包里找不到 ${PluginParser.MANIFEST}")
        val prefix = manifestPath.removeSuffix(PluginParser.MANIFEST)
        val skipped = mutableListOf<String>()
        val files = LinkedHashMap<String, String>()
        var manifest: String? = null
        entries.forEach { (path, bytes) ->
            if (!path.startsWith(prefix)) { skipped += "$path（不在插件目录内）"; return@forEach }
            val rel = path.removePrefix(prefix)
            if (rel.isEmpty() || rel.endsWith("/")) return@forEach
            val text = decodeText(bytes)
            if (text == null) { skipped += "$rel（不是 UTF-8 文本，插件只收脚本与模板）"; return@forEach }
            if (rel == PluginParser.MANIFEST) manifest = text else files[rel] = text
        }
        return Normalized(manifest ?: throw PackageException("${PluginParser.MANIFEST} 读取失败"), files, skipped)
    }

    /** 含 NUL 或解不成合法 UTF-8 的当二进制。去掉 BOM：Windows 记事本存的脚本带它，远端 sh 会把它当命令名。 */
    fun decodeText(bytes: ByteArray): String? {
        if (bytes.any { it == 0.toByte() }) return null
        val decoder = Charsets.UTF_8.newDecoder()
        val text = runCatching { decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull() ?: return null
        // 同理去掉 CRLF：Windows 上编辑过的脚本在 sh 里会报 `$'\r': command not found`
        return text.removePrefix("\uFEFF").replace("\r\n", "\n")
    }

    fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                // zip slip：条目名带 .. 的一律拒收
                if (name.split('/').any { it == ".." }) throw PackageException("压缩包里有非法路径：$name")
                if (out.size >= MAX_ENTRIES) throw PackageException("压缩包文件数超过 $MAX_ENTRIES")
                val data = zip.readBytes()
                total += data.size
                if (total > MAX_RAW_BYTES) throw PackageException("压缩包解开后超过 ${MAX_RAW_BYTES / 1024 / 1024}MB")
                out[name] = data
            }
        }
        if (out.isEmpty()) throw PackageException("压缩包是空的或不是 zip 格式")
        return out
    }

    /**
     * 从剪贴板或 AI 回复中提取插件 JSON（支持单文件插件对象 `{...}` 或数组格式插件集 `[...]`）：
     * AI 常在 ```json 代码块前后附带解释说明，先抽代码块，再兜底取外层 `{...}` 或 `[...]`。
     */
    fun extractManifestJson(raw: String): String {
        val cleaned = raw.removePrefix("\uFEFF").replace("\r\n", "\n").trim()
        // 优先提取 ```json ... ``` 或 ``` ... ``` 中的 JSON 对象或数组
        val fence = Regex("```(?:json)?\\s*\\n([\\{\\[].*?[\\}\\]])\\s*\\n```", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        fence.find(cleaned)?.let { return it.groupValues[1].trim() }
        val objStart = cleaned.indexOf('{')
        val arrStart = cleaned.indexOf('[')
        val useArray = arrStart >= 0 && (objStart < 0 || arrStart < objStart)
        if (useArray) {
            val end = cleaned.lastIndexOf(']')
            if (end > arrStart) return cleaned.substring(arrStart, end + 1).trim()
        } else if (objStart >= 0) {
            val end = cleaned.lastIndexOf('}')
            if (end > objStart) return cleaned.substring(objStart, end + 1).trim()
        }
        return cleaned
    }

    /**
     * 把目录/内置插件打包成单文件 JSON（内嵌 files），方便分享给同事或贴给 AI 当模板改写。
     */
    fun toSingleFileJson(manifestText: String, files: Map<String, String>): String {
        val obj = Json.parseObject(manifestText).toMutableMap()
        val merged = LinkedHashMap<String, String>()
        obj.obj("files")?.forEach { (k, v) -> if (v is String) merged[k] = v }
        merged.putAll(files)
        if (merged.isNotEmpty()) obj["files"] = merged
        return Json.stringify(obj)
    }

    /**
     * 按用户填写的服务名与说明定制一键开发提示词；留空时返回原模板。
     */
    fun customizeDevPrompt(template: String, serviceName: String, serviceDesc: String): String {
        val name = serviceName.trim()
        val desc = serviceDesc.trim()
        if (name.isEmpty() && desc.isEmpty()) return template
        val marker = "## 我的服务说明"
        val head = template.substringBefore(marker).trimEnd()
        return buildString {
            append(head)
            append("\n\n")
            append(marker)
            append("\n\n")
            if (name.isNotEmpty()) appendLine("- 服务名称：$name")
            if (desc.isNotEmpty()) appendLine(desc)
        }
    }

    /** 校验并规整插件下载 URL，仅允许 http/https。不合法返回 null。 */
    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
        val hostPart = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        if (hostPart.isBlank() || hostPart.any { it.isWhitespace() }) return null
        return trimmed
    }

    /**
     * 解析插件集条目的远程地址：支持完整 http/https URL，也支持相对于插件集 manifest URL 的相对路径。
     */
    fun resolveBundleItemUrl(baseUrl: String?, itemUrl: String): String? {
        val trimmed = itemUrl.trim()
        if (trimmed.isEmpty()) return null
        normalizeUrl(trimmed)?.let { return it }
        val base = baseUrl?.let(::normalizeUrl) ?: return null
        return runCatching {
            val resolved = java.net.URI(base).resolve(trimmed).toString()
            normalizeUrl(resolved)
        }.getOrNull()
    }
}
