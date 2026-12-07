package net.lighttools.lightmux.ops

/**
 * AI 一键诊断：拼提示词、解析回复、给每个处理步骤定风险。全部纯逻辑。
 *
 * 安全边界只有一条，而且写死在这里而不是交给提示词去约束：**AI 的输出只是建议**。
 * - 首选让 AI 从插件声明过的动作里挑（参数也只能填动作声明过的那些）——这些动作写插件的人审过；
 * - 确实需要额外命令时，命令原样展示，风险等级取 AI 自报与本地规则判定的**较高者**，
 *   并且在新终端里执行，每一行输出都让用户看见；
 * - 任何一步都要用户点确认，danger 级要手输主机名。AI 自称「只读」不会让确认少一步。
 */
object AiDiagnosis {

    data class Advice(
        val summary: String,
        /** ok / warn / critical */
        val severity: String,
        val rootCause: String,
        val steps: List<Step>,
    )

    sealed interface Step {
        val title: String
        val reason: String

        data class PluginAction(
            override val title: String,
            override val reason: String,
            val ref: ActionRef,
            val risk: Risk,
        ) : Step

        data class Command(
            override val title: String,
            override val reason: String,
            val command: String,
            val risk: Risk,
        ) : Step

        /** 只能人工处理的建议，或者 AI 引用了不存在的动作（[reason] 里会写明）。 */
        data class Note(override val title: String, override val reason: String) : Step
    }

    const val MAX_CONTEXT_CHARS = 12_000

    data class Context(
        val hostLabel: String,
        val panel: RunReport?,
        /** ai.context 采集动作的输出（日志等）。 */
        val collected: String?,
        /** 最近一次失败任务：动作名 + 退出码 + 日志尾部。 */
        val failedJob: String?,
        val question: String?,
    )

    fun systemPrompt(plugin: OpsPlugin): String = buildString {
        appendLine("你是资深 Linux 运维工程师，正在通过手机 SSH 客户端 lightmux 帮现场工程师排查「${plugin.name}」相关问题。")
        appendLine("根据给出的检查结果、数据与日志，判断根因并给出处理步骤。要求：")
        appendLine("1. 只依据给出的信息推理，信息不足时明确说需要先执行哪个只读检查，不要编造。")
        appendLine("2. 处理步骤优先使用下面「可用动作」里的动作（填 action 与 params，params 只能用该动作列出的参数）；")
        appendLine("   只有可用动作覆盖不了时才给 command（单条 shell 命令，可用 && 连接，不要交互式命令）。")
        appendLine("3. 每一步标注 risk：read=只读；change=会改变状态但可恢复；danger=可能中断业务或丢数据。宁高勿低。")
        appendLine("4. 步骤按执行顺序排列，最多 6 步；没有问题时 steps 可以为空。")
        appendLine("5. 只输出一个 JSON 对象，不要任何其他文字，格式：")
        appendLine("""{"summary":"一句话结论","severity":"ok|warn|critical","root_cause":"根因分析（可多句）","steps":[{"title":"步骤标题","reason":"为什么做这步","action":"动作id或空","params":{"参数id":"值"},"command":"shell命令或空","risk":"read|change|danger"}]}""")
        appendLine()
        appendLine("可用动作：")
        plugin.actions.forEach { a ->
            append("- ${a.id}（${a.label}，${a.kind.name.lowercase()}，risk=${a.risk.id}）")
            if (a.description.isNotBlank()) append("：${a.description}")
            appendLine()
            a.params.forEach { p ->
                append("    · 参数 ${p.id}（${p.label}，${p.type.id}")
                if (p.options.isNotEmpty()) append("，可选 ${p.options.joinToString("/") { it.value }}")
                appendLine("）")
            }
        }
        if (plugin.ai.hint.isNotBlank()) {
            appendLine()
            appendLine("服务背景知识：")
            appendLine(plugin.ai.hint.trim())
        }
    }

    fun userPrompt(ctx: Context): String {
        val body = buildString {
            appendLine("主机：${ctx.hostLabel}")
            ctx.panel?.let { r ->
                if (r.checks.isNotEmpty()) {
                    appendLine()
                    appendLine("## 检查结果")
                    r.checks.forEach { c ->
                        append("- [${c.status}] ${c.title}")
                        if (c.detail.isNotBlank()) append(" —— ${c.detail}")
                        appendLine()
                    }
                }
                if (r.kv.isNotEmpty()) {
                    appendLine()
                    appendLine("## 数据")
                    r.kv.forEach { (k, v) -> appendLine("- $k: $v") }
                }
                r.tables.forEach { (name, rows) ->
                    appendLine()
                    appendLine("## 表 $name（${rows.size} 行）")
                    rows.take(40).forEach { row -> appendLine("- " + row.entries.joinToString("; ") { "${it.key}=${it.value}" }) }
                }
            }
            ctx.failedJob?.let {
                appendLine()
                appendLine("## 最近失败的任务")
                appendLine(it.trim())
            }
            ctx.collected?.let {
                appendLine()
                appendLine("## 采集到的日志与状态")
                appendLine(it.trim())
            }
            appendLine()
            appendLine("## 需求")
            appendLine(ctx.question?.takeIf { it.isNotBlank() } ?: "分析当前状态是否有问题，找出根因并给出处理步骤。")
        }
        return clip(body, MAX_CONTEXT_CHARS)
    }

    /**
     * 超长时**保头保尾**砍中间：头部是检查结论，尾部是需求和最新日志，中间的旧日志最不要紧。
     */
    fun clip(text: String, max: Int): String {
        if (text.length <= max) return text
        val head = max * 2 / 3
        val tail = max - head - 40
        return text.take(head) + "\n…（中间省略 ${text.length - head - tail} 字）…\n" + text.takeLast(tail)
    }

    /** 没配 AI 接口时一键复制的完整提示词：粘到任何聊天 AI 里都能用，回复再粘回来解析。 */
    fun clipboardPrompt(plugin: OpsPlugin, ctx: Context): String =
        systemPrompt(plugin) + "\n---\n" + userPrompt(ctx)

    /**
     * 解析 AI 回复。模型常在 JSON 外面裹一层 ```json 代码块或几句客套话，取第一个 `{` 到最后一个 `}`。
     * @return null = 回复里找不到能解析的 JSON
     */
    fun parse(reply: String, plugin: OpsPlugin): Advice? {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { Json.parseObject(reply.substring(start, end + 1)) }.getOrNull() ?: return null
        @Suppress("UNCHECKED_CAST")
        val steps = obj.list("steps").orEmpty().mapNotNull { it as? Map<*, *> }.map { stepOf(it as Map<String, Any?>, plugin) }
        return Advice(
            summary = obj.str("summary").orEmpty(),
            severity = obj.str("severity")?.takeIf { it in setOf("ok", "warn", "critical") } ?: "warn",
            rootCause = obj.str("root_cause").orEmpty(),
            steps = steps,
        )
    }

    /**
     * 回复里的一步 → [Step]。单插件诊断与综合巡检的跨服务分析共用这一份规则：
     * 动作必须是该插件声明过的、参数只留声明过的、风险只升不降。
     *
     * @param plugin null = AI 指向了不存在 / 没参与巡检的插件，带动作的步骤降级为 [Step.Note]
     */
    fun stepOf(s: Map<String, Any?>, plugin: OpsPlugin?): Step {
        val title = s.str("title").orEmpty().ifBlank { "处理步骤" }
        val reason = s.str("reason").orEmpty()
        val declared = Risk.of(s.str("risk")) ?: Risk.Change
        val actionId = s.str("action")?.trim().orEmpty()
        val command = s.str("command")?.trim().orEmpty()
        return when {
            actionId.isNotEmpty() -> {
                val action = plugin?.action(actionId)
                if (action == null) {
                    Step.Note(title, "AI 引用了插件里不存在的动作「$actionId」，已忽略。$reason")
                } else {
                    val params = s.obj("params").orEmpty()
                        .filterKeys { k -> action.params.any { it.id == k } }
                        .mapValues { (_, v) -> if (v is String) v else Json.stringify(v) }
                    Step.PluginAction(title, reason, ActionRef(action.id, action.label, params), Risk.max(action.risk, declared))
                }
            }
            command.isNotEmpty() -> Step.Command(title, reason, command, Risk.max(declared, CommandRisk.classify(command)))
            else -> Step.Note(title, reason)
        }
    }
}

/**
 * 给任意 shell 命令定一个**下限**风险。AI 自报的风险只能往上抬，不能往下压。
 *
 * 判定是保守的：认不出来的命令一律当 change。宁可让用户多点一次确认，
 * 也不能让一条 `rm -rf` 因为 AI 写了 `"risk":"read"` 就少了一道手输主机名。
 */
object CommandRisk {

    private val DANGER = listOf(
        Regex("""\brm\s+(-\S*\s+)*-\S*[rRf]"""),
        Regex("""\bmkfs(\.\w+)?\b"""),
        Regex("""\bdd\s+.*\bof="""),
        Regex("""\b(shutdown|reboot|poweroff|halt)\b"""),
        Regex("""\binit\s+[06]\b"""),
        Regex("""\bsystemctl\s+(\S+\s+)*(stop|disable|mask|kill|isolate)\b"""),
        Regex("""\bdocker\s+(\S+\s+)*(rm|rmi|kill|prune)\b"""),
        Regex("""\bdocker\s+(volume|network|system|image|container)\s+(rm|prune)\b"""),
        Regex("""\bdocker[- ]compose\s+(\S+\s+)*down\b"""),
        Regex("""\bkill\s+-(9|KILL)\b"""),
        Regex("""\b(pkill|killall)\b"""),
        Regex("""\biptables\s+(\S+\s+)*-(F|X|P)\b"""),
        Regex("""\b(userdel|groupdel|wipefs|fdisk|parted|sgdisk|lvremove|vgremove|pvremove)\b"""),
        Regex("""\b(chmod|chown)\s+(\S+\s+)*-R\b"""),
        Regex("""\btruncate\b"""),
        Regex("""(?i)\bdrop\s+(database|table)\b"""),
        Regex("""\b(curl|wget)\b[^|]*\|\s*(sudo\s+)?(ba)?sh\b"""),
        Regex(""">\s*/dev/(sd|nvme|vd|xvd)"""),
        Regex("""\b(apt|apt-get|yum|dnf|zypper)\s+(\S+\s+)*(remove|purge|erase|autoremove)\b"""),
    )

    /** 只读命令的首词白名单。管道里每一段都得在白名单里，整条才算只读。 */
    private val READ_HEADS = setOf(
        "cat", "ls", "ll", "df", "du", "free", "uptime", "ps", "top", "htop", "journalctl", "dmesg", "uname",
        "hostname", "whoami", "id", "date", "grep", "egrep", "awk", "head", "tail", "wc", "sort", "uniq", "less",
        "more", "ss", "netstat", "ip", "ping", "dig", "nslookup", "lsblk", "blkid", "mount", "findmnt", "stat",
        "file", "which", "type", "command", "env", "printenv", "echo", "lscpu", "lsof", "vmstat", "iostat",
        "nproc", "getenforce", "sestatus", "timedatectl", "hostnamectl", "test", "[", "true", "cut", "tr", "sed",
        "find", "readlink", "realpath", "md5sum", "sha256sum", "openssl", "nc", "telnet", "traceroute", "tracepath",
    )

    private val READ_SUBCOMMANDS = mapOf(
        "systemctl" to setOf("status", "is-active", "is-enabled", "is-failed", "show", "list-units", "list-unit-files", "cat"),
        "docker" to setOf("ps", "logs", "info", "inspect", "version", "images", "stats", "top", "port", "df", "events"),
        "podman" to setOf("ps", "logs", "info", "inspect", "version", "images", "stats", "top", "port"),
        "kubectl" to setOf("get", "describe", "logs", "top", "version", "explain"),
        "git" to setOf("status", "log", "diff", "show", "branch"),
    )

    fun classify(command: String): Risk {
        val cmd = command.trim()
        if (DANGER.any { it.containsMatchIn(cmd) }) return Risk.Danger
        // 重定向写文件、命令替换里藏东西：都不是只读
        if (Regex("""(^|[^0-9&])>""").containsMatchIn(cmd.replace(Regex("""2>&1|>\s*/dev/null|2>\s*/dev/null"""), ""))) return Risk.Change
        if (cmd.contains("$(") || cmd.contains('`')) return Risk.Change
        val segments = cmd.split(Regex("""\|\||&&|;|\|""")).map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return Risk.Change
        val allRead = segments.all { seg ->
            val words = seg.split(Regex("""\s+""")).dropWhile { it == "sudo" || it.contains('=') && !it.startsWith("-") }
            val head = words.firstOrNull()?.substringAfterLast('/') ?: return@all false
            when {
                head == "sed" -> words.none { it.startsWith("-i") }
                head == "find" -> words.none { it == "-delete" || it == "-exec" || it == "-execdir" }
                head in READ_SUBCOMMANDS -> words.drop(1).firstOrNull { !it.startsWith("-") } in READ_SUBCOMMANDS.getValue(head)
                else -> head in READ_HEADS
            }
        }
        return if (allRead) Risk.Read else Risk.Change
    }
}
