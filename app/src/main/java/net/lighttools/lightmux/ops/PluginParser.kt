package net.lighttools.lightmux.ops

/**
 * `plugin.json` + 包内文件 → [OpsPlugin]，顺带做完全部校验。
 *
 * 校验要**一次报全**而不是遇错即停：企业开发者（或者替他写插件的 AI）改一次、导入一次、
 * 只看到一条错误再去改下一条，来回几轮人就放弃了。每条问题都带字段路径，
 * 可以原样贴回给 AI 让它修。
 */
object PluginParser {

    const val SCHEMA = 1
    const val MANIFEST = "plugin.json"

    /** 单文件上限。插件是脚本不是制品，超过这个数多半是把二进制或日志误打了进去。 */
    const val MAX_FILE_BYTES = 256 * 1024
    const val MAX_TOTAL_BYTES = 1024 * 1024
    const val MAX_TIMEOUT_SEC = 6 * 3600

    private val ID = Regex("^[a-z0-9][a-z0-9._-]{1,47}$")
    private val ACTION_ID = Regex("^[a-z][a-z0-9_]{0,39}$")
    private val PARAM_ID = Regex("^[a-z][a-z0-9_]{0,31}$")
    /** 远端会按这个路径落盘，必须挡住 `..` 和绝对路径，也不收空格与 shell 元字符。 */
    private val FILE_PATH = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]*(/[A-Za-z0-9_][A-Za-z0-9._-]*)*$")
    private val SHELLS = setOf("sh", "bash")
    val STATUSES = setOf("ok", "warn", "fail", "unknown", "info")

    /**
     * @param manifestText `plugin.json` 原文
     * @param packageFiles 包里除清单以外的文件（相对路径 → 内容）。清单里的 `files` 内嵌文件会与它合并，
     *                     同名时以包内文件为准——单文件插件和目录插件走的是同一条路
     */
    fun parse(manifestText: String, packageFiles: Map<String, String> = emptyMap()): ParseOutcome {
        val root = try {
            Json.parseObject(manifestText)
        } catch (e: Json.ParseException) {
            return ParseOutcome.Invalid(listOf(PluginIssue(MANIFEST, formatJsonError(manifestText, e))))
        }
        return parse(root, packageFiles)
    }

    /** 供插件集等已解析成 Map 的调用方复用同一套校验规则。 */
    fun parse(root: Map<String, Any?>, packageFiles: Map<String, String> = emptyMap()): ParseOutcome =
        Ctx(root, packageFiles).run()

    /** 把校验错误格式化为可直接贴给 AI 修复的纯文本清单。 */
    fun formatIssues(issues: List<PluginIssue>): String =
        issues.joinToString("\n") { "• ${it.path}：${it.message}" }

    /** 把字节偏移换算成「第几行第几列 + 上下文片段」，方便开发者和 AI 一次定位语法错。 */
    internal fun formatJsonError(text: String, e: Json.ParseException): String {
        val pos = e.offset.coerceIn(0, text.length)
        var line = 1
        var col = 1
        for (i in 0 until pos) {
            if (text[i] == '\n') { line++; col = 1 } else col++
        }
        val start = (pos - 16).coerceAtLeast(0)
        val end = (pos + 20).coerceAtMost(text.length)
        val snippet = text.substring(start, end).replace("\n", "\\n").replace("\r", "")
        val hint = when {
            e.message?.contains("expected key") == true -> "（常见原因：对象末尾多写了逗号，或键名没加双引号）"
            e.message?.contains("expected ',' or '}'") == true || e.message?.contains("expected ',' or ']'") == true ->
                "（常见原因：字段之间漏了逗号，或字符串内的双引号未写成 \\\"）"
            e.message?.contains("unterminated string") == true -> "（常见原因：字符串未闭合，或脚本换行未写成 \\n）"
            e.message?.contains("top level is not an object") == true -> "（插件清单顶层必须是 JSON 对象 {...}）"
            else -> ""
        }
        val near = if (snippet.isNotBlank()) "，附近：「$snippet」" else ""
        return "JSON 格式错误（第 $line 行第 $col 列）：${e.message}$near$hint"
    }

    private val ROOT_TYPOS = mapOf(
        "action" to "actions",
        "scripts" to "files",
        "ui" to "panel",
        "schemaVersion" to "schema",
        "schema_version" to "schema",
    )

    private class Ctx(val root: Map<String, Any?>, val packageFiles: Map<String, String>) {
        val issues = mutableListOf<PluginIssue>()
        val warnings = mutableListOf<PluginIssue>()

        fun err(path: String, msg: String) { issues += PluginIssue(path, msg) }
        fun warn(path: String, msg: String) { warnings += PluginIssue(path, msg) }

        fun run(): ParseOutcome {
            ROOT_TYPOS.forEach { (bad, good) ->
                if (bad in root && good !in root) {
                    warn(bad, "检测到常见拼写差异「$bad」，规范字段名是「$good」")
                }
            }
            val schema = root.long("schema")
            if (schema == null) {
                val hint = if ("schemaVersion" in root || "schema_version" in root) "（请改用字段名 \"schema\": $SCHEMA）" else ""
                err("schema", "缺少 schema（当前为 $SCHEMA）$hint")
            } else if (schema.toInt() != SCHEMA) {
                err("schema", "不支持的 schema $schema，本版本只认 $SCHEMA")
            }

            val id = root.str("id").orEmpty()
            if (!ID.matches(id)) err("id", "id「$id」不合法：必须是 2～48 位小写字母、数字、点、横杠、下划线，且以字母或数字开头（如 acme.redis）")
            val name = root.str("name").orEmpty().ifBlank { err("name", "缺少 name（插件显示名）"); id }
            val version = root.str("version").orEmpty().ifBlank { err("version", "缺少 version（如 1.0.0）"); "0" }
            val shell = root.str("shell") ?: "sh"
            if (shell !in SHELLS) err("shell", "shell 只能是 sh 或 bash，当前为「$shell」")

            val files = collectFiles()
            val actions = parseActions(files)
            val panel = parsePanel(actions)
            val ai = parseAi(actions)

            if (actions.isEmpty()) err("actions", "至少要有一个动作")
            if (panel.refresh == null && panel.sections.any { it is PanelSection.Checks || it is PanelSection.Table || it is PanelSection.Stats }) {
                err("panel.refresh", "面板里有检查 / 表格 / 指标区块，但没有指定 refresh 检查动作，它们永远是空的")
            }

            if (issues.isNotEmpty()) return ParseOutcome.Invalid(issues.toList())
            return ParseOutcome.Ok(
                OpsPlugin(
                    id = id,
                    name = name,
                    version = version,
                    description = root.str("description").orEmpty(),
                    author = root.str("author").orEmpty(),
                    icon = root.str("icon").orEmpty().take(4),
                    shell = shell,
                    actions = actions,
                    panel = panel,
                    ai = ai,
                    files = files,
                ),
                warnings.toList(),
            )
        }

        private fun collectFiles(): Map<String, String> {
            val merged = LinkedHashMap<String, String>()
            root.obj("files")?.forEach { (path, content) ->
                if (content !is String) err("files.$path", "内嵌文件的内容必须是字符串") else merged[path] = content
            }
            if (root["files"] != null && root.obj("files") == null) err("files", "files 必须是「路径 → 文件内容」的对象")
            merged.putAll(packageFiles)
            var total = 0
            merged.forEach { (path, content) ->
                if (!FILE_PATH.matches(path)) err("files.$path", "文件路径只能由字母、数字、点、横杠、下划线和 / 组成，不能以 / 开头或包含 ..")
                val size = content.toByteArray().size
                total += size
                if (size > MAX_FILE_BYTES) err("files.$path", "单个文件超过 ${MAX_FILE_BYTES / 1024}KB，插件只放脚本与模板")
            }
            if (total > MAX_TOTAL_BYTES) err("files", "插件文件总计超过 ${MAX_TOTAL_BYTES / 1024}KB")
            return merged
        }

        private fun parseActions(files: Map<String, String>): List<OpsAction> {
            val raw = root.list("actions")
            if (raw == null) {
                val hint = if ("action" in root) "（检测到字段 \"action\"，请改为数组 \"actions\"）" else ""
                err("actions", "缺少 actions 数组$hint")
                return emptyList()
            }
            val seen = mutableSetOf<String>()
            val existingFilesHint = if (files.isEmpty()) "" else "；当前已有文件：${files.keys.take(5).joinToString(", ")}${if (files.size > 5) " 等" else ""}"
            return raw.mapIndexedNotNull { i, item ->
                val p = "actions[$i]"
                @Suppress("UNCHECKED_CAST")
                val a = item as? Map<String, Any?> ?: run { err(p, "必须是对象"); return@mapIndexedNotNull null }
                val id = a.str("id").orEmpty()
                if (!ACTION_ID.matches(id)) err("$p.id", "动作 id「$id」不合法：必须是小写字母开头的 snake_case（如 restart_daemon）")
                if (!seen.add(id)) err("$p.id", "动作 id「$id」重复")
                val kind = when (a.str("kind") ?: "action") {
                    "check" -> ActionKind.Check
                    "action" -> ActionKind.Action
                    else -> { err("$p.kind", "kind 只能是 check 或 action"); ActionKind.Action }
                }
                val risk = Risk.of(a.str("risk") ?: if (kind == ActionKind.Check) "read" else "change")
                    ?: run { err("$p.risk", "risk 只能是 read / change / danger"); Risk.Change }
                if (kind == ActionKind.Check && risk != Risk.Read) err("$p.risk", "check 动作只读，risk 必须是 read")
                val privilege = a.str("privilege") ?: "user"
                if (privilege != "user" && privilege != "root") err("$p.privilege", "privilege 只能是 user 或 root")
                val script = a.str("script").orEmpty()
                if (script.isBlank()) err("$p.script", "缺少 script（如 scripts/status.sh）")
                else if (script !in files) err("$p.script", "脚本 $script 不在插件包里（目录插件放对应路径，单文件插件写进 files$existingFilesHint）")
                val defaultTimeout = if (kind == ActionKind.Check) 60 else 1800
                val timeout = (a.long("timeout") ?: defaultTimeout.toLong()).toInt()
                if (timeout !in 1..MAX_TIMEOUT_SEC) err("$p.timeout", "timeout 取值 1～$MAX_TIMEOUT_SEC 秒")
                OpsAction(
                    id = id,
                    label = a.str("label").orEmpty().ifBlank { id },
                    description = a.str("description").orEmpty(),
                    kind = kind,
                    risk = risk,
                    root = privilege == "root",
                    script = script,
                    timeoutSec = timeout,
                    dryRun = a.bool("dryRun") == true,
                    confirm = a.str("confirm").orEmpty(),
                    params = parseParams(a.list("params"), "$p.params"),
                    hidden = a.bool("hidden") == true,
                )
            }
        }

        private fun parseParams(raw: List<Any?>?, path: String): List<OpsParam> {
            if (raw == null) return emptyList()
            val seen = mutableSetOf<String>()
            val parsed = raw.mapIndexedNotNull { i, item ->
                val p = "$path[$i]"
                @Suppress("UNCHECKED_CAST")
                val m = item as? Map<String, Any?> ?: run { err(p, "必须是对象"); return@mapIndexedNotNull null }
                val id = m.str("id").orEmpty()
                if (!PARAM_ID.matches(id)) err("$p.id", "参数 id 必须是小写字母开头的 snake_case，最长 32 位")
                if (!seen.add(id)) err("$p.id", "参数 id「$id」重复")
                val type = ParamType.of(m.str("type") ?: "string")
                    ?: run { err("$p.type", "type 只能是 string / text / password / number / bool / select"); ParamType.Text }
                val options = m.list("options").orEmpty().mapNotNull { o ->
                    when (o) {
                        is String -> ParamOption(o, o)
                        is Map<*, *> -> (o["value"] as? String)?.let { ParamOption(it, (o["label"] as? String) ?: it) }
                        else -> null
                    }
                }
                if (type == ParamType.Select && options.isEmpty()) err("$p.options", "select 类型必须给 options")
                val pattern = m.str("pattern")?.let {
                    runCatching { Regex(it) }.getOrElse { _ -> err("$p.pattern", "正则写错了：$it"); null }
                }
                val default = when (val d = m["default"]) {
                    null -> if (type == ParamType.Bool) "false" else if (type == ParamType.Select) options.firstOrNull()?.value.orEmpty() else ""
                    is Boolean -> d.toString()
                    is Long -> d.toString()
                    is Double -> if (d == Math.floor(d)) d.toLong().toString() else d.toString()
                    else -> d.toString()
                }
                if (type == ParamType.Password && m["default"] != null) err("$p.default", "password 参数不允许写默认值（会被打进插件包）")
                val visibleWhen = m.str("when")?.let { expr ->
                    WhenExpr.parse(expr) ?: run { err("$p.when", "when 表达式看不懂：$expr（支持 a == 'x'、a != 'x'、a、!a，用 && / || 连接）"); null }
                }
                OpsParam(
                    id = id,
                    label = m.str("label").orEmpty().ifBlank { id },
                    type = type,
                    default = default,
                    required = m.bool("required") == true,
                    options = options,
                    pattern = pattern,
                    placeholder = m.str("placeholder").orEmpty(),
                    help = m.str("help").orEmpty(),
                    visibleWhen = visibleWhen,
                )
            }
            val ids = parsed.map { it.id }.toSet()
            parsed.forEachIndexed { i, param ->
                param.visibleWhen?.keys()?.filter { it !in ids }?.forEach {
                    err("$path[$i].when", "引用了不存在的参数 $it")
                }
            }
            return parsed
        }

        private fun parsePanel(actions: List<OpsAction>): OpsPanel {
            val panel = root.obj("panel") ?: return OpsPanel(refresh = null, sections = emptyList())
            val byId = actions.associateBy { it.id }
            val refresh = panel.str("refresh")
            if (refresh != null) {
                val a = byId[refresh]
                if (a == null) err("panel.refresh", "refresh 指向不存在的动作 $refresh")
                else if (a.kind != ActionKind.Check) err("panel.refresh", "refresh 必须是 check 动作")
            }
            val sections = panel.list("sections").orEmpty().mapIndexedNotNull { i, item ->
                val p = "panel.sections[$i]"
                @Suppress("UNCHECKED_CAST")
                val s = item as? Map<String, Any?> ?: run { err(p, "必须是对象"); return@mapIndexedNotNull null }
                val title = s.str("title").orEmpty()
                when (s.str("type")) {
                    "stats" -> PanelSection.Stats(
                        title,
                        s.list("items").orEmpty().mapNotNull { it as? Map<*, *> }.map { m ->
                            StatItem(
                                label = m["label"] as? String ?: "",
                                value = m["value"] as? String ?: "",
                                status = m["status"] as? String,
                            )
                        }.also { if (it.isEmpty()) err("$p.items", "stats 区块至少要一项") },
                    )
                    "checks" -> PanelSection.Checks(title)
                    "table" -> {
                        val source = s.str("source").orEmpty()
                        if (source.isBlank()) err("$p.source", "table 必须指定 source（脚本里 lm_row 的表名）")
                        val columns = s.list("columns").orEmpty().mapNotNull { c ->
                            when (c) {
                                is String -> TableColumn(c, c)
                                is Map<*, *> -> (c["key"] as? String)?.let { TableColumn(it, (c["label"] as? String) ?: it) }
                                else -> null
                            }
                        }
                        if (columns.isEmpty()) err("$p.columns", "table 至少要一列")
                        PanelSection.Table(
                            title = title,
                            source = source,
                            columns = columns,
                            statusField = s.str("status"),
                            rowActions = parseRefs(s.list("actions"), "$p.actions", byId),
                            empty = s.str("empty").orEmpty(),
                        )
                    }
                    "actions" -> PanelSection.Actions(title, parseRefs(s.list("items"), "$p.items", byId))
                    "text" -> PanelSection.Text(title, s.str("text").orEmpty())
                    else -> { err("$p.type", "type 只能是 stats / checks / table / actions / text"); null }
                }
            }
            return OpsPanel(refresh, sections)
        }

        private fun parseRefs(raw: List<Any?>?, path: String, byId: Map<String, OpsAction>): List<ActionRef> =
            raw.orEmpty().mapIndexedNotNull { i, item ->
                val ref = when (item) {
                    is String -> ActionRef(item, null, emptyMap())
                    is Map<*, *> -> ActionRef(
                        action = item["action"] as? String ?: "",
                        label = item["label"] as? String,
                        params = (item["params"] as? Map<*, *>).orEmpty()
                            .mapNotNull { (k, v) -> (k as? String)?.let { it to (v?.toString() ?: "") } }.toMap(),
                    )
                    else -> null
                }
                if (ref == null) { err("$path[$i]", "必须是动作 id 或 {action, label, params}"); return@mapIndexedNotNull null }
                val target = byId[ref.action]
                if (target == null) {
                    val avail = if (byId.isEmpty()) "" else "（已声明动作：${byId.keys.take(8).joinToString(", ")}）"
                    err("$path[$i]", "引用了不存在的动作 ${ref.action}$avail")
                } else ref.params.keys.filter { k -> target.params.none { it.id == k } }.forEach {
                    val availParams = if (target.params.isEmpty()) "该动作未声明任何参数" else "可用参数：${target.params.joinToString(", ") { p -> p.id }}"
                    err("$path[$i].params.$it", "动作 ${ref.action} 没有参数 $it（$availParams）")
                }
                ref
            }

        private fun parseAi(actions: List<OpsAction>): OpsAi {
            val ai = root.obj("ai") ?: return OpsAi(null, "")
            val context = ai.str("context")
            if (context != null) {
                val a = actions.firstOrNull { it.id == context }
                if (a == null) err("ai.context", "context 指向不存在的动作 $context")
                else if (a.kind != ActionKind.Check) err("ai.context", "context 必须是 check 动作（只读采集）")
            }
            return OpsAi(context, ai.str("hint").orEmpty())
        }
    }
}
