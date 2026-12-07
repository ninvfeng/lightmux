package net.lighttools.lightmux.ops

/**
 * 一键综合巡检：一次跑完多个插件的面板刷新（refresh 检查），汇总成整体健康概览、
 * Markdown 报告与跨服务 AI 关联分析的提示词。全部纯逻辑，执行在 [net.lighttools.lightmux.ui.ops.OpsInspectViewModel]。
 *
 * 巡检复用每个插件已有的 refresh 动作，不要求插件为巡检另写脚本——
 * 企业自建插件导入即可参与巡检，这是「现场部署后快速巡检维护」能成立的前提。
 */
object Inspection {

    /** 插件脚本用 `lm_absent` 声明「这台机器没部署这个服务」，巡检归为未部署而不是异常。 */
    const val ABSENT_KEY = "lm_absent"

    /** 排序即严重程度：报告与列表都按这个顺序把坏的排前面。 */
    enum class Outcome(val id: String) {
        Fail("fail"), RunError("error"), Warn("warn"), Unknown("unknown"), Ok("ok"), Absent("absent");

        val label: String
            get() = when (this) {
                Fail -> "异常"; RunError -> "执行失败"; Warn -> "警告"; Unknown -> "未知"; Ok -> "正常"; Absent -> "未部署"
            }

        val emoji: String
            get() = when (this) {
                Fail -> "❌"; RunError -> "⛔"; Warn -> "⚠️"; Unknown -> "❔"; Ok -> "✅"; Absent -> "➖"
            }

        /** 给界面状态圆点用的 ok / warn / fail / unknown。 */
        val dot: String
            get() = when (this) {
                Fail, RunError -> "fail"; Warn -> "warn"; Ok -> "ok"; Unknown, Absent -> "unknown"
            }
    }

    data class Result(
        val plugin: OpsPlugin,
        val outcome: Outcome,
        val report: RunReport?,
        val exitCode: Int?,
        val error: String?,
        val durationMs: Long,
    ) {
        /** 需要处理的检查项：fail → warn → unknown。 */
        val problems: List<CheckItem>
            get() = report?.checks.orEmpty().filter { it.status in PROBLEM }.sortedBy { CHECK_ORDER[it.status] ?: 9 }

        val absentReason: String? get() = report?.kv?.get(ABSENT_KEY)
    }

    data class Summary(
        val total: Int,
        val counts: Map<Outcome, Int>,
        /** 检查项层面的计数（fail / warn / unknown / ok / info）。 */
        val checks: Map<String, Int>,
    ) {
        fun count(o: Outcome) = counts[o] ?: 0

        /** 整体结论：有异常就是异常；执行失败算警告——它说明「没查成」，不说明服务坏了。 */
        val overall: Outcome
            get() = when {
                count(Outcome.Fail) > 0 -> Outcome.Fail
                count(Outcome.Warn) > 0 || count(Outcome.RunError) > 0 -> Outcome.Warn
                count(Outcome.Unknown) > 0 -> Outcome.Unknown
                count(Outcome.Ok) > 0 -> Outcome.Ok
                else -> Outcome.Unknown
            }
    }

    private val PROBLEM = setOf("fail", "warn", "unknown")
    private val CHECK_ORDER = mapOf("fail" to 0, "warn" to 1, "unknown" to 2, "info" to 3, "ok" to 4)

    /** 能参与巡检的插件：声明了 refresh 且动作存在。 */
    fun eligible(plugins: List<OpsPlugin>): List<OpsPlugin> =
        plugins.filter { p -> p.panel.refresh?.let(p::action) != null }

    fun outcomeOf(report: RunReport?, exitCode: Int?, error: String?): Outcome {
        if (error != null || report == null) return Outcome.RunError
        if (report.kv.containsKey(ABSENT_KEY)) return Outcome.Absent
        // 脚本中途崩了又没吐出任何检查项：不能显示成「未知」糊弄过去，明确算执行失败
        if (exitCode != null && exitCode != 0 && report.checks.isEmpty()) return Outcome.RunError
        return when (report.worst) {
            "fail" -> Outcome.Fail
            "warn" -> Outcome.Warn
            "ok" -> Outcome.Ok
            else -> Outcome.Unknown
        }
    }

    fun result(plugin: OpsPlugin, report: RunReport?, exitCode: Int?, error: String?, durationMs: Long): Result {
        val err = error ?: if (report != null && exitCode != null && exitCode != 0 && report.checks.isEmpty() && !report.kv.containsKey(ABSENT_KEY)) {
            "刷新脚本退出码 $exitCode" + (report.log.lastOrNull { it.isNotBlank() }?.let { "：${it.take(200)}" } ?: "")
        } else null
        return Result(plugin, outcomeOf(report, exitCode, err), report, exitCode, err, durationMs)
    }

    fun summarize(results: List<Result>): Summary {
        val counts = results.groupingBy { it.outcome }.eachCount()
        val checks = results.filter { it.outcome != Outcome.Absent }
            .flatMap { it.report?.checks.orEmpty() }
            .groupingBy { it.status }.eachCount()
        return Summary(results.size, counts, checks)
    }

    /** 坏的排前面，同级保持插件原顺序。 */
    fun sorted(results: List<Result>): List<Result> = results.sortedBy { it.outcome.ordinal }

    /**
     * 插件面板上 stats 区块的「标签：值」，作为报告里的关键指标。
     * 用面板而不是原始 kv：kv 是给模板用的内部键（`state_status`），面板标签才是人看的。
     */
    fun metrics(r: Result): List<Pair<String, String>> {
        val data = r.report?.kv.orEmpty()
        return r.plugin.panel.sections.filterIsInstance<PanelSection.Stats>().flatMap { it.items }.mapNotNull { item ->
            val v = ParamForm.expand(item.value, data).trim()
            if (v.isEmpty() || v == "-" || v == "—") null else item.label to v
        }
    }

    // ---- Markdown 报告 ----------------------------------------------------------------

    private fun cell(s: String) = s.replace("|", "\\|").replace(Regex("\\s*\\n\\s*"), " ").trim()

    private fun checkEmoji(status: String) = when (status) {
        "fail" -> "❌"; "warn" -> "⚠️"; "ok" -> "✅"; "info" -> "ℹ️"; else -> "❔"
    }

    private fun summaryLine(s: Summary): String =
        listOf(Outcome.Ok, Outcome.Warn, Outcome.Fail, Outcome.Unknown, Outcome.RunError, Outcome.Absent)
            .filter { s.count(it) > 0 }
            .joinToString(" · ") { "${it.label} ${s.count(it)}" }

    private fun checksLine(s: Summary): String {
        val total = s.checks.values.sum()
        val parts = listOf("fail" to "异常", "warn" to "警告", "unknown" to "未知", "ok" to "正常", "info" to "提示")
            .mapNotNull { (k, label) -> s.checks[k]?.takeIf { it > 0 }?.let { "$label $it" } }
        return "共 $total 项" + if (parts.isEmpty()) "" else "（" + parts.joinToString(" · ") + "）"
    }

    /**
     * 结构化 Markdown 报告：一屏能看完的总览表在前，需要处理的问题紧跟其后，
     * 各服务完整检查项放最后——转发到工作群时，看的人通常只读前两段。
     */
    fun markdown(hostLabel: String, time: String, results: List<Result>): String = buildString {
        val s = summarize(results)
        val ordered = sorted(results)
        appendLine("# 综合巡检报告")
        appendLine()
        appendLine("- **主机**：$hostLabel")
        appendLine("- **时间**：$time")
        appendLine("- **结论**：${s.overall.emoji} ${s.overall.label} —— ${summaryLine(s)}")
        appendLine("- **检查项**：${checksLine(s)}")
        appendLine()
        appendLine("## 总览")
        appendLine()
        appendLine("| 服务 | 结论 | 异常 | 警告 | 关键指标 |")
        appendLine("|---|---|---|---|---|")
        ordered.forEach { r ->
            val checks = r.report?.checks.orEmpty()
            val keyMetrics = when (r.outcome) {
                Outcome.Absent -> r.absentReason.orEmpty()
                Outcome.RunError -> r.error.orEmpty()
                else -> metrics(r).take(4).joinToString("；") { "${it.first} ${it.second}" }
            }
            appendLine(
                "| ${cell(r.plugin.icon + " " + r.plugin.name)} | ${r.outcome.emoji} ${r.outcome.label} | " +
                    "${checks.count { it.status == "fail" }} | ${checks.count { it.status == "warn" }} | ${cell(keyMetrics)} |"
            )
        }
        val withProblems = ordered.filter { it.outcome != Outcome.Absent && it.problems.isNotEmpty() }
        appendLine()
        appendLine("## 需要处理的问题")
        appendLine()
        if (withProblems.isEmpty()) {
            appendLine("无。所有已部署服务的检查项均正常。")
        } else {
            withProblems.forEach { r ->
                appendLine("### ${r.plugin.icon} ${r.plugin.name}")
                r.problems.forEach { c ->
                    append("- ${checkEmoji(c.status)} **${cell(c.title)}**")
                    if (c.detail.isNotBlank()) append(" —— ${cell(c.detail)}")
                    c.fix?.let { f -> append("（建议操作：${f.label ?: f.action}）") }
                    appendLine()
                }
                appendLine()
            }
        }
        val errors = ordered.filter { it.outcome == Outcome.RunError }
        if (errors.isNotEmpty()) {
            appendLine("## 执行失败")
            appendLine()
            errors.forEach { appendLine("- ${it.plugin.name}：${cell(it.error ?: "未知错误")}") }
            appendLine()
        }
        appendLine("## 各服务详情")
        ordered.filter { it.outcome != Outcome.Absent && it.outcome != Outcome.RunError }.forEach { r ->
            appendLine()
            appendLine("### ${r.plugin.icon} ${r.plugin.name} —— ${r.outcome.emoji} ${r.outcome.label}")
            val m = metrics(r)
            if (m.isNotEmpty()) {
                appendLine()
                appendLine(m.joinToString(" · ") { "${it.first}：${cell(it.second)}" })
            }
            val checks = r.report?.checks.orEmpty().sortedBy { CHECK_ORDER[it.status] ?: 9 }
            if (checks.isNotEmpty()) {
                appendLine()
                checks.forEach { c ->
                    append("- ${checkEmoji(c.status)} ${cell(c.title)}")
                    if (c.detail.isNotBlank()) append(" —— ${cell(c.detail)}")
                    appendLine()
                }
            }
        }
        val absent = ordered.filter { it.outcome == Outcome.Absent }
        if (absent.isNotEmpty()) {
            appendLine()
            appendLine("## 未部署")
            appendLine()
            absent.forEach { appendLine("- ${it.plugin.name}：${cell(it.absentReason ?: "未部署")}") }
        }
        appendLine()
        appendLine("> 由 lightmux 运维插件综合巡检生成")
    }.trimEnd() + "\n"

    // ---- 跨服务 AI 关联分析 ----------------------------------------------------------------

    const val MAX_CONTEXT_CHARS = 14_000

    data class CrossStep(val pluginId: String?, val pluginName: String?, val step: AiDiagnosis.Step)

    data class CrossAdvice(
        val summary: String,
        /** ok / warn / critical */
        val severity: String,
        val rootCause: String,
        val steps: List<CrossStep>,
    )

    fun systemPrompt(plugins: List<OpsPlugin>): String = buildString {
        appendLine("你是资深 Linux 运维工程师，正在通过手机 SSH 客户端 lightmux 帮现场工程师分析一台服务器的「综合巡检」结果。")
        appendLine("巡检一次跑了多个服务插件的健康检查。请做**跨服务关联分析**：")
        appendLine("1. 找出多个异常背后的共同根因（例如磁盘写满同时导致数据库写失败、Redis 快照失败、Nginx 502；内存耗尽导致 OOM Kill 连锁重启），不要逐条复述检查结果。")
        appendLine("2. 只依据给出的信息推理，信息不足时明确说需要先执行哪个插件的哪个只读检查，不要编造。")
        appendLine("3. 处理步骤优先使用下面「可用动作」（填 plugin、action 与 params，params 只能用该动作列出的参数）；覆盖不了时才给 command（单条 shell 命令，不要交互式命令）。")
        appendLine("4. 每一步标注 risk：read=只读；change=会改变状态但可恢复；danger=可能中断业务或丢数据。宁高勿低。按执行顺序，先处理根因，最多 8 步；全部正常时 steps 为空。")
        appendLine("5. 只输出一个 JSON 对象，不要任何其他文字，格式：")
        appendLine("""{"summary":"一句话结论","severity":"ok|warn|critical","root_cause":"跨服务的根因与关联分析（可多句）","steps":[{"title":"步骤标题","reason":"为什么做这步","plugin":"插件id或空","action":"动作id或空","params":{"参数id":"值"},"command":"shell命令或空","risk":"read|change|danger"}]}""")
        appendLine()
        appendLine("可用动作（按插件）：")
        plugins.forEach { p ->
            appendLine("[${p.id}] ${p.name}")
            p.actions.filter { it.id != p.panel.refresh && it.id != p.ai.context }.forEach { a ->
                append("- ${a.id}（${a.label}，${a.kind.name.lowercase()}，risk=${a.risk.id}）")
                if (a.params.isNotEmpty()) append(" 参数：" + a.params.joinToString("、") { pr ->
                    pr.id + if (pr.options.isNotEmpty()) "=" + pr.options.joinToString("/") { it.value } else ""
                })
                appendLine()
            }
        }
        val hints = plugins.filter { it.ai.hint.isNotBlank() }
        if (hints.isNotEmpty()) {
            appendLine()
            appendLine("各服务背景知识：")
            hints.forEach { appendLine("[${it.id}] ${it.ai.hint.trim()}") }
        }
    }

    fun userPrompt(hostLabel: String, results: List<Result>, question: String?): String {
        val s = summarize(results)
        val body = buildString {
            appendLine("主机：$hostLabel")
            appendLine("整体：${s.overall.label}（${summaryLine(s)}）")
            sorted(results).forEach { r ->
                appendLine()
                appendLine("## [${r.plugin.id}] ${r.plugin.name} —— ${r.outcome.label}")
                when (r.outcome) {
                    Outcome.Absent -> appendLine(r.absentReason ?: "未部署")
                    Outcome.RunError -> appendLine("巡检执行失败：${r.error}")
                    else -> {
                        val m = metrics(r)
                        if (m.isNotEmpty()) appendLine("指标：" + m.joinToString("；") { "${it.first} ${it.second}" })
                        r.report?.checks.orEmpty().sortedBy { CHECK_ORDER[it.status] ?: 9 }.forEach { c ->
                            // 正常项只留标题：省篇幅，又能让 AI 知道「这个查过了没问题」
                            if (c.status == "ok") appendLine("- [ok] ${c.title}")
                            else appendLine("- [${c.status}] ${c.title}" + if (c.detail.isNotBlank()) " —— ${c.detail}" else "")
                        }
                    }
                }
            }
            appendLine()
            appendLine("## 需求")
            appendLine(question?.takeIf { it.isNotBlank() } ?: "对以上巡检结果做跨服务关联分析，找出根因并给出按优先级排列的处理步骤。")
        }
        return AiDiagnosis.clip(body, MAX_CONTEXT_CHARS)
    }

    fun clipboardPrompt(hostLabel: String, results: List<Result>, question: String?): String =
        systemPrompt(results.map { it.plugin }) + "\n---\n" + userPrompt(hostLabel, results, question)

    /**
     * 解析跨服务分析回复。每一步按 `plugin` 找到参与巡检的插件，再走与单插件诊断同一套步骤规则
     * （[AiDiagnosis.stepOf]）：引用了没参与巡检的插件 / 不存在的动作，一律降级为人工处理说明。
     */
    fun parseAdvice(reply: String, plugins: List<OpsPlugin>): CrossAdvice? {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { Json.parseObject(reply.substring(start, end + 1)) }.getOrNull() ?: return null
        val steps = obj.list("steps").orEmpty().mapNotNull { it as? Map<*, *> }.map { raw ->
            @Suppress("UNCHECKED_CAST")
            val s = raw as Map<String, Any?>
            val pid = s.str("plugin")?.trim().orEmpty()
            val plugin = plugins.firstOrNull { it.id == pid }
                ?: plugins.firstOrNull { pid.isNotEmpty() && it.name.equals(pid, ignoreCase = true) }
            CrossStep(plugin?.id, plugin?.name, AiDiagnosis.stepOf(s, plugin))
        }
        return CrossAdvice(
            summary = obj.str("summary").orEmpty(),
            severity = obj.str("severity")?.takeIf { it in setOf("ok", "warn", "critical") } ?: "warn",
            rootCause = obj.str("root_cause").orEmpty(),
            steps = steps,
        )
    }
}
