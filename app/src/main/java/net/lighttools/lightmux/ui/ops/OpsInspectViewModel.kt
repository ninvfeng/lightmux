package net.lighttools.lightmux.ui.ops

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import net.lighttools.lightmux.data.Host
import net.lighttools.lightmux.data.HostStore
import net.lighttools.lightmux.ops.AiClient
import net.lighttools.lightmux.ops.AiConfigStore
import net.lighttools.lightmux.ops.AiDiagnosis
import net.lighttools.lightmux.ops.CommandRisk
import net.lighttools.lightmux.ops.Inspection
import net.lighttools.lightmux.ops.OpsPlugin
import net.lighttools.lightmux.ops.OpsRunner
import net.lighttools.lightmux.ops.PluginRepository
import net.lighttools.lightmux.ops.Risk
import net.lighttools.lightmux.ops.SudoPasswordRequired
import net.lighttools.lightmux.session.SessionManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 单个插件在本轮巡检里的进度。 */
sealed interface InspectItem {
    data object Pending : InspectItem
    data object Running : InspectItem
    data class Done(val result: Inspection.Result) : InspectItem
}

sealed interface InspectAi {
    data object Idle : InspectAi
    data class Working(val stage: String) : InspectAi
    data class Manual(val prompt: String) : InspectAi
    data class Done(val advice: Inspection.CrossAdvice) : InspectAi
    data class Failed(val message: String, val prompt: String?) : InspectAi
}

/**
 * 一键综合巡检。一台主机一个实例，离开再回来结果还在（页面状态放 ViewModel，CLAUDE.md 架构要点 ④）。
 *
 * 只跑各插件的 refresh 检查（只读、几秒内完成），所以批量跑不需要逐个确认；
 * 改动类处理一律跳到对应插件面板，走面板上那一套确认 / 预演 / 审计流程，不在这里另开口子。
 */
class OpsInspectViewModel(
    private val hostStore: HostStore,
    private val plugins: PluginRepository,
    private val runner: OpsRunner,
    private val aiStore: AiConfigStore,
    private val sessions: SessionManager,
    val hostId: String,
) : ViewModel() {

    var host by mutableStateOf<Host?>(null); private set
    var available by mutableStateOf<List<OpsPlugin>>(emptyList()); private set
    var selected by mutableStateOf<Set<String>>(emptySet()); private set
    var missing by mutableStateOf(false); private set

    var items by mutableStateOf<Map<String, InspectItem>>(emptyMap()); private set
    var running by mutableStateOf(false); private set
    var finishedAt by mutableStateOf(0L); private set
    var elapsedMs by mutableStateOf(0L); private set

    /** 本轮因为缺 sudo 密码没跑成的插件；拿到密码后只补跑它们。 */
    private var sudoBlocked: Set<String> = emptySet()
    var sudoPrompt by mutableStateOf(false); private set
    var sudoWrong by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set

    var ai by mutableStateOf<InspectAi>(InspectAi.Idle); private set
    var aiOpen by mutableStateOf(false); private set
    var commandRequest by mutableStateOf<CommandRequest?>(null); private set
    private var aiJob: Job? = null
    private var runJob: Job? = null

    init {
        viewModelScope.launch {
            plugins.ensureLoaded()
            host = hostStore.get(hostId)
            available = Inspection.eligible(plugins.installed.value.map { it.plugin })
            if (host == null) { missing = true; return@launch }
            selected = available.map { it.id }.toSet()
        }
    }

    /** 已完成的结果，按插件列表顺序。 */
    val results: List<Inspection.Result>
        get() = available.mapNotNull { (items[it.id] as? InspectItem.Done)?.result }

    val summary: Inspection.Summary? get() = results.takeIf { it.isNotEmpty() }?.let(Inspection::summarize)

    fun toggle(id: String) {
        if (running) return
        selected = if (id in selected) selected - id else selected + id
    }

    fun selectAll(all: Boolean) {
        if (running) return
        selected = if (all) available.map { it.id }.toSet() else emptySet()
    }

    fun start() = run(available.filter { it.id in selected }, fresh = true)

    /**
     * @param fresh true = 新一轮，清空旧结果；false = 补跑（sudo 补密码后），只替换这几个插件的结果
     */
    private fun run(targets: List<OpsPlugin>, fresh: Boolean) {
        val h = host ?: return
        if (targets.isEmpty() || running) return
        running = true
        if (fresh) {
            items = targets.associate { it.id to InspectItem.Pending }
            ai = InspectAi.Idle
        } else {
            items = items + targets.associate { it.id to InspectItem.Pending }
        }
        sudoBlocked = emptySet()
        val t0 = System.currentTimeMillis()
        runJob = viewModelScope.launch {
            // 同一条 SSH 连接上并发开 channel；限 3 个，免得一口气把老旧机器的 sshd MaxSessions 打满
            val gate = Semaphore(3)
            targets.map { p -> async { gate.withPermit { inspectOne(h, p) } } }.awaitAll()
            elapsedMs = System.currentTimeMillis() - t0
            finishedAt = System.currentTimeMillis()
            running = false
            if (sudoBlocked.isNotEmpty() && !runner.hasSudoPassword(h.id)) {
                sudoWrong = false
                sudoPrompt = true
            }
        }
    }

    private suspend fun inspectOne(h: Host, p: OpsPlugin) {
        items = items + (p.id to InspectItem.Running)
        val action = p.panel.refresh?.let(p::action)
        val t0 = System.currentTimeMillis()
        val result = if (action == null) {
            Inspection.result(p, null, null, "插件没有声明 refresh 动作", 0)
        } else try {
            val run = runner.check(h, p, action)
            Inspection.result(p, run.report, run.exitCode, null, System.currentTimeMillis() - t0)
        } catch (e: SudoPasswordRequired) {
            sudoBlocked = sudoBlocked + p.id
            Inspection.result(p, null, null, "需要 sudo 密码", System.currentTimeMillis() - t0)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Inspection.result(p, null, null, e.message ?: e.javaClass.simpleName, System.currentTimeMillis() - t0)
        }
        items = items + (p.id to InspectItem.Done(result))
    }

    fun cancel() {
        runJob?.cancel()
        running = false
        // 被取消的插件回到「未巡检」，不留一个永远转圈的 Running
        items = items.filterValues { it is InspectItem.Done }
    }

    fun submitSudo(password: String) {
        val h = host ?: return
        busy = true
        viewModelScope.launch {
            try {
                if (runner.provideSudoPassword(h, password)) {
                    sudoPrompt = false
                    run(available.filter { it.id in sudoBlocked }, fresh = false)
                } else {
                    sudoWrong = true
                }
            } catch (e: Exception) {
                sudoPrompt = false
            } finally {
                busy = false
            }
        }
    }

    fun dismissSudo() { sudoPrompt = false }

    // ---- 报告 ----------------------------------------------------------------

    private fun hostLabel(): String = host?.let { "${it.name}（${it.endpoint}）" }.orEmpty() +
        (results.firstNotNullOfOrNull { it.report?.kv?.get("os") }?.let { " · $it" } ?: "")

    fun reportMarkdown(): String = Inspection.markdown(
        hostLabel = hostLabel(),
        time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(finishedAt.takeIf { it > 0 } ?: System.currentTimeMillis())),
        results = results,
    )

    // ---- 跨服务 AI 关联分析 ----------------------------------------------------------------

    fun openAi() { aiOpen = true; if (ai is InspectAi.Failed) ai = InspectAi.Idle }
    fun closeAi() { aiOpen = false }

    fun analyze(question: String?) {
        val rs = results
        if (rs.isEmpty()) return
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            val label = hostLabel()
            val prompt = Inspection.clipboardPrompt(label, rs, question)
            try {
                val cfg = aiStore.snapshot()
                if (!cfg.ready) { ai = InspectAi.Manual(prompt); return@launch }
                ai = InspectAi.Working("AI 关联分析中…")
                val reply = AiClient.chat(cfg, Inspection.systemPrompt(rs.map { it.plugin }), Inspection.userPrompt(label, rs, question))
                ai = Inspection.parseAdvice(reply, rs.map { it.plugin })?.let { InspectAi.Done(it) }
                    ?: InspectAi.Failed("AI 返回的内容不是约定的 JSON：${reply.take(300)}", prompt)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ai = InspectAi.Failed(e.message ?: e.javaClass.simpleName, prompt)
            }
        }
    }

    fun pasteAiReply(text: String): Boolean {
        val advice = Inspection.parseAdvice(text, results.map { it.plugin }) ?: return false
        ai = InspectAi.Done(advice)
        return true
    }

    fun resetAi() {
        aiJob?.cancel()
        ai = InspectAi.Idle
    }

    fun requestCommand(step: AiDiagnosis.Step.Command) {
        commandRequest = CommandRequest(step.title, step.command, Risk.max(step.risk, CommandRisk.classify(step.command)))
    }

    fun dismissCommand() { commandRequest = null }

    /** 同面板：AI 给的命令在新终端里执行，输出全程可见。 */
    fun runCommandInTerminal(): String? {
        val h = host ?: return null
        val c = commandRequest ?: return null
        commandRequest = null
        aiOpen = false
        return sessions.create(h, loginCommand = c.command).id
    }
}
