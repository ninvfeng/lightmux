package net.lighttools.lightmux.ops

/**
 * 企业插件集（Plugin Bundle / Manifest JSON）解析与增量合并纯逻辑。
 *
 * 支持两种分发格式：
 * 1) 标准插件集对象（推荐）：
 *    `{ "schema": 1, "type": "bundle", "name": "ACME 运维插件集", "version": "1.0.0", "plugins": [ ... ] }`
 * 2) 极简数组格式：
 *    `[ { <plugin1> }, { <plugin2> } ]`
 *
 * `plugins` 数组中的每个条目可以是：
 * - 内联单文件插件对象（含 `schema`、`id`、`actions`、`files` 等）
 * - 远程引用对象（`{ "url": "https://... 或相对路径", "id": "可选", "name": "可选", "version": "可选" }`）
 *
 * 批量导入采用**保留已有自定义插件 + 按 id 增量合并**策略：未出现在插件集里的现有插件不受影响；
 * 版本与内容指纹都未变化的插件跳过；版本号或内容有变化的插件更新。
 */
object PluginBundle {

    const val SCHEMA = 1
    const val MAX_PLUGINS = 50

    sealed interface Entry {
        val index: Int

        data class Inline(
            override val index: Int,
            val manifest: Map<String, Any?>,
            val manifestJson: String,
        ) : Entry

        data class Remote(
            override val index: Int,
            val url: String,
            val hintId: String?,
            val hintName: String?,
            val hintVersion: String?,
        ) : Entry
    }

    data class Spec(
        val name: String,
        val version: String,
        val description: String,
        val entries: List<Entry>,
    )

    sealed interface ParseResult {
        data class Ok(val spec: Spec) : ParseResult
        data class Invalid(val issues: List<PluginIssue>) : ParseResult
    }

    /** 已安装的自定义插件轻量快照，用来判断是否新增 / 更新 / 跳过。 */
    data class ExistingMeta(val id: String, val version: String, val fingerprint: String)

    sealed interface MergeDecision {
        data object Add : MergeDecision
        data class Update(val oldVersion: String, val newVersion: String, val contentChangedOnly: Boolean) : MergeDecision
        data class Skip(val version: String) : MergeDecision
    }

    enum class ItemStatus { Added, Updated, Skipped, Failed }

    data class ItemResult(
        val id: String,
        val name: String,
        val status: ItemStatus,
        val detail: String,
    )

    data class ImportSummary(
        val bundleName: String,
        val bundleVersion: String,
        val items: List<ItemResult>,
    ) {
        val addedCount: Int get() = items.count { it.status == ItemStatus.Added }
        val updatedCount: Int get() = items.count { it.status == ItemStatus.Updated }
        val skippedCount: Int get() = items.count { it.status == ItemStatus.Skipped }
        val failedCount: Int get() = items.count { it.status == ItemStatus.Failed }

        /** 生成清晰的纯文本明细，既用于结果弹窗，也方便一键复制排查。 */
        fun formatReport(): String = buildString {
            val header = buildString {
                if (bundleName.isNotBlank()) append(bundleName)
                if (bundleVersion.isNotBlank()) append(if (isNotEmpty()) " v$bundleVersion" else "v$bundleVersion")
            }
            if (header.isNotBlank()) appendLine(header)
            appendLine("新增 $addedCount · 更新 $updatedCount · 跳过 $skippedCount · 失败 $failedCount")
            if (items.isNotEmpty()) {
                appendLine()
                items.forEach { item ->
                    val tag = when (item.status) {
                        ItemStatus.Added -> "[新增]"
                        ItemStatus.Updated -> "[更新]"
                        ItemStatus.Skipped -> "[跳过]"
                        ItemStatus.Failed -> "[失败]"
                    }
                    val title = if (item.name.isNotBlank() && item.name != item.id) "${item.name} (${item.id})" else item.id
                    appendLine("$tag $title：${item.detail}")
                }
            }
        }.trimEnd()
    }

    /**
     * 快速判断一段 JSON 文本是不是企业插件集（数组，或包含 plugins 数组 / type=="bundle" 的对象）。
     * 解析失败返回 false，让单插件解析器报出带行列号的语法错误。
     */
    fun isBundleJson(rawText: String): Boolean {
        val extracted = PluginPackage.extractManifestJson(rawText)
        val parsed = runCatching { Json.parse(extracted) }.getOrNull() ?: return false
        return when (parsed) {
            is List<*> -> true
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val obj = parsed as Map<String, Any?>
                obj.str("type") == "bundle" || obj["plugins"] != null
            }
            else -> false
        }
    }

    /**
     * 解析并校验企业插件集清单。
     * @param baseUrl 若插件集本身来自远程 URL，用于解析条目的相对 URL。
     */
    fun parse(rawText: String, baseUrl: String? = null): ParseResult {
        val extracted = PluginPackage.extractManifestJson(rawText)
        val parsed = try {
            Json.parse(extracted)
        } catch (e: Json.ParseException) {
            return ParseResult.Invalid(listOf(PluginIssue("bundle", PluginParser.formatJsonError(extracted, e))))
        }

        val issues = mutableListOf<PluginIssue>()
        var name = ""
        var version = ""
        var description = ""
        val rawPlugins: List<Any?>

        when (parsed) {
            is List<*> -> {
                rawPlugins = parsed
            }
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val root = parsed as Map<String, Any?>
                val schema = root.long("schema")
                if (schema != null && schema.toInt() != SCHEMA) {
                    issues += PluginIssue("schema", "不支持的插件集 schema $schema，本版本只认 $SCHEMA")
                }
                val type = root.str("type")
                if (type != null && type != "bundle") {
                    issues += PluginIssue("type", "插件集 type 必须是 \"bundle\"，当前为「$type」")
                }
                name = root.str("name").orEmpty()
                version = root.str("version").orEmpty()
                description = root.str("description").orEmpty()
                val list = root.list("plugins")
                if (list == null) {
                    issues += PluginIssue("plugins", "缺少 plugins 数组（每个元素为单文件插件对象或 { \"url\": \"https://...\" }）")
                    return ParseResult.Invalid(issues)
                }
                rawPlugins = list
            }
            else -> {
                return ParseResult.Invalid(listOf(PluginIssue("bundle", "插件集顶层必须是 JSON 对象或数组")))
            }
        }

        if (rawPlugins.isEmpty()) {
            issues += PluginIssue("plugins", "plugins 数组为空，至少需要包含 1 个插件")
        } else if (rawPlugins.size > MAX_PLUGINS) {
            issues += PluginIssue("plugins", "单次插件集最多包含 $MAX_PLUGINS 个插件，当前为 ${rawPlugins.size} 个")
        }

        val entries = mutableListOf<Entry>()
        rawPlugins.forEachIndexed { idx, item ->
            val p = "plugins[$idx]"
            @Suppress("UNCHECKED_CAST")
            val obj = item as? Map<String, Any?>
            if (obj == null) {
                issues += PluginIssue(p, "条目必须是 JSON 对象（完整插件对象或远程引用 {\"url\": \"...\"}）")
                return@forEachIndexed
            }
            val remoteUrl = obj.str("url")
            if (!remoteUrl.isNullOrBlank()) {
                val resolved = PluginPackage.resolveBundleItemUrl(baseUrl, remoteUrl)
                if (resolved == null) {
                    issues += PluginIssue("$p.url", "无效的远程地址「$remoteUrl」（请填写 http:// 或 https:// 地址）")
                } else {
                    entries += Entry.Remote(
                        index = idx,
                        url = resolved,
                        hintId = obj.str("id"),
                        hintName = obj.str("name"),
                        hintVersion = obj.str("version"),
                    )
                }
            } else {
                entries += Entry.Inline(
                    index = idx,
                    manifest = obj,
                    manifestJson = Json.stringify(obj),
                )
            }
        }

        if (issues.isNotEmpty()) return ParseResult.Invalid(issues)
        return ParseResult.Ok(Spec(name = name, version = version, description = description, entries = entries))
    }

    /**
     * 增量更新决策：
     * - 未安装过自定义版本 → Add
     * - 版本号与内容指纹完全一致 → Skip
     * - 否则 → Update
     */
    fun decideMerge(incoming: OpsPlugin, existing: ExistingMeta?): MergeDecision {
        if (existing == null) return MergeDecision.Add
        if (existing.version == incoming.version && existing.fingerprint == incoming.fingerprint) {
            return MergeDecision.Skip(incoming.version)
        }
        return MergeDecision.Update(
            oldVersion = existing.version,
            newVersion = incoming.version,
            contentChangedOnly = existing.version == incoming.version,
        )
    }
}
