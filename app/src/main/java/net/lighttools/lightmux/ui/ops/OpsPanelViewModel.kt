package net.lighttools.lightmux.ui.ops

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.lighttools.lightmux.data.Host
import net.lighttools.lightmux.data.HostStore
import net.lighttools.lightmux.ops.ActionKind
import net.lighttools.lightmux.ops.ActionRef
import net.lighttools.lightmux.ops.AiClient
import net.lighttools.lightmux.ops.AiConfigStore
import net.lighttools.lightmux.ops.AiDiagnosis
import net.lighttools.lightmux.ops.CommandRisk
import net.lighttools.lightmux.ops.JobPhase
import net.lighttools.lightmux.ops.OpsAction
import net.lighttools.lightmux.ops.OpsJob
import net.lighttools.lightmux.ops.OpsPlugin
import net.lighttools.lightmux.ops.OpsRunner
import net.lighttools.lightmux.ops.ParamForm
import net.lighttools.lightmux.ops.PluginRepository
import net.lighttools.lightmux.ops.Risk
import net.lighttools.lightmux.ops.RunReport
import net.lighttools.lightmux.ops.SudoPasswordRequired
import net.lighttools.lightmux.session.SessionManager

/** 表单：动作 + 当前填写值 + 来源（面板 / 修复 / AI，进审计）。 */
data class FormRequest(val action: OpsAction, val values: Map<String, String>, val origin: String)

/** 待确认的执行。 */
data class ConfirmRequest(val action: OpsAction, val values: Map<String, String>, val origin: String)

/** 检查类动作（日志、测速）的结果，以半屏展示。 */
data class CheckSheet(val title: String, val report: RunReport?, val exitCode: Int?, val error: String?)

/** AI 给的 shell 命令：确认后在新终端里执行。 */
data class CommandRequest(val title: String, val command: String, val risk: Risk)

sealed interface AiState {
    data object Idle : AiState
    data class Working(val stage: String) : AiState
    /** 没配置 AI 接口：给出可复制的完整提示词，用户贴到任意 AI，再把回复贴回来。 */
    data class Manual(val prompt: String) : AiState
    data class Done(val advice: AiDiagnosis.Advice) : AiState
    data class Failed(val message: String, val prompt: String?) : AiState
}

/**
 * 插件面板。一台主机 × 一个插件一个实例（按 key 分开），离开再回来读数还在。
 *
 * 状态全在这里，页面只画：中央栈约定「页面状态放 ViewModel」（CLAUDE.md 架构要点 ④）。
 */
class OpsPanelViewModel(
    private val hostStore: HostStore,
    private val plugins: PluginRepository,
    val runner: OpsRunner,
    private val aiStore: AiConfigStore,
    private val sessions: SessionManager,
    val hostId: String,
    val pluginId: String,
) : ViewModel() {

    var host by mutableStateOf<Host?>(null); private set
    var plugin by mutableStateOf<OpsPlugin?>(null); private set
    var missing by mutableStateOf(false); private set

    var report by mutableStateOf<RunReport?>(null); private set
    var refreshing by mutableStateOf(false); private set
    var refreshError by mutableStateOf<String?>(null); private set
    var refreshedAt by mutableStateOf(0L); private set

    var form by mutableStateOf<FormRequest?>(null); private set
    var confirm by mutableStateOf<ConfirmRequest?>(null); private set
    var checkSheet by mutableStateOf<CheckSheet?>(null); private set
    var jobSheet by mutableStateOf<String?>(null); private set
    var commandRequest by mutableStateOf<CommandRequest?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    /** sudo 密码框：非空 = 正在等密码，值是拿到密码后要重试的那件事。 */
    var sudoRetry by mutableStateOf<(() -> Unit)?>(null); private set
    var sudoWrong by mutableStateOf(false); private set

    var ai by mutableStateOf<AiState>(AiState.Idle); private set
    var aiOpen by mutableStateOf(false); private set
    private var aiJob: Job? = null

    init {
        viewModelScope.launch {
            plugins.ensureLoaded()
            host = hostStore.get(hostId)
            plugin = plugins.find(pluginId)
            if (host == null || plugin == null) { missing = true; return@launch }
            refresh()
        }
    }

    /** 面板数据：插件声明的 refresh 检查。模板 `${key}` 从 kv 取值。 */
    val data: Map<String, String> get() = report?.kv.orEmpty()

    fun refresh() {
        val h = host ?: return
        val p = plugin ?: return
        val action = p.panel.refresh?.let(p::action) ?: return
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                val run = runner.check(h, p, action)
                report = run.report
                refreshError = if (run.exitCode == 0) null else "刷新脚本退出码 ${run.exitCode}" +
                    (run.report.log.lastOrNull { it.isNotBlank() }?.let { "：$it" } ?: "")
                refreshedAt = System.currentTimeMillis()
            } catch (e: SudoPasswordRequired) {
                askSudo { refresh() }
            } catch (e: Exception) {
                refreshError = e.message ?: e.javaClass.simpleName
            } finally {
                refreshing = false
            }
        }
    }

    private fun askSudo(retry: () -> Unit) {
        sudoWrong = false
        sudoRetry = retry
    }

    fun submitSudo(password: String) {
        val h = host ?: return
        val retry = sudoRetry ?: return
        busy = true
        viewModelScope.launch {
            try {
                if (runner.provideSudoPassword(h, password)) {
                    sudoRetry = null
                    retry()
                } else {
                    sudoWrong = true
                }
            } catch (e: Exception) {
                sudoRetry = null
                error = e.message
            } finally {
                busy = false
            }
        }
    }

    fun dismissSudo() { sudoRetry = null }

    // ---- 动作入口 ----------------------------------------------------------------

    /**
     * 面板按钮、一键修复、表格行按钮、AI 步骤——四个入口全走这一个函数，确认规则只有一份。
     *
     * @param row 表格行按钮才有，用来展开 `${row.x}`
     */
    fun open(ref: ActionRef, origin: String, row: Map<String, String> = emptyMap()) {
        val p = plugin ?: return
        val action = p.action(ref.action) ?: run { error = "插件里没有动作 ${ref.action}"; return }
        val preset = ref.params.mapValues { (_, v) -> ParamForm.expand(v, data, row) }
        val values = ParamForm.initial(action.params, preset)
        // 按钮自带参数（「重启容器 web」「修复」）且校验通过时跳过表单：再弹一个已经填好的表单是纯粹多点一下。
        // 不带参数的入口（「安装 Docker」）一律给表单——默认值再合理，安装来源也该让人看一眼再走
        val needsForm = ParamForm.validate(action.params, values).isNotEmpty() ||
            (preset.isEmpty() && ParamForm.visible(action.params, values).isNotEmpty())
        if (needsForm) form = FormRequest(action, values, origin) else proceed(action, values, origin)
    }

    private var consumedPending: Any? = null

    /**
     * 从综合巡检跳进来时自动打开指定动作。[token] 用来去重：返回到这一页时页面会重新组合，
     * 同一次跳转只能弹一次，不然每次回来都冒一个确认框。
     */
    fun openPending(token: Any, ref: ActionRef) {
        if (consumedPending === token) return
        consumedPending = token
        viewModelScope.launch {
            snapshotFlow { plugin }.first { it != null }
            open(ref, origin = "inspect")
        }
    }

    fun updateForm(values: Map<String, String>) {
        form = form?.copy(values = values)
    }

    fun dismissForm() { form = null }

    fun submitForm() {
        val f = form ?: return
        if (ParamForm.validate(f.action.params, f.values).isNotEmpty()) return
        form = null
        proceed(f.action, f.values, f.origin)
    }

    private fun proceed(action: OpsAction, values: Map<String, String>, origin: String) {
        if (action.kind == ActionKind.Check) runCheck(action, values) else confirm = ConfirmRequest(action, values, origin)
    }

    fun dismissConfirm() { confirm = null }

    fun execute(dryRun: Boolean) {
        val c = confirm ?: return
        confirm = null
        startJob(c.action, c.values, dryRun, c.origin)
    }

    private fun startJob(action: OpsAction, values: Map<String, String>, dryRun: Boolean, origin: String) {
        val h = host ?: return
        val p = plugin ?: return
        busy = true
        viewModelScope.launch {
            try {
                val job = runner.start(h, p, action, values, dryRun, origin)
                jobSheet = job.id
                watchForRefresh(job)
            } catch (e: SudoPasswordRequired) {
                askSudo { startJob(action, values, dryRun, origin) }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    /** 改动类任务一结束就刷新面板：用户点完「修复」最想看的就是那盏灯有没有变绿。 */
    private fun watchForRefresh(job: OpsJob) {
        if (job.dryRun) return
        viewModelScope.launch {
            job.state.first { it.finished }
            refresh()
        }
    }

    private fun runCheck(action: OpsAction, values: Map<String, String>) {
        val h = host ?: return
        val p = plugin ?: return
        checkSheet = CheckSheet(action.label, null, null, null)
        viewModelScope.launch {
            checkSheet = try {
                val run = runner.check(h, p, action, values)
                CheckSheet(action.label, run.report, run.exitCode, null)
            } catch (e: SudoPasswordRequired) {
                askSudo { runCheck(action, values) }
                null
            } catch (e: Exception) {
                CheckSheet(action.label, null, null, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun dismissCheck() { checkSheet = null }

    fun showJob(id: String) { jobSheet = id }
    fun dismissJob() { jobSheet = null }

    fun cancelJob(job: OpsJob) {
        viewModelScope.launch {
            runCatching { runner.cancel(job) }.onFailure { error = it.message }
        }
    }

    fun clearError() { error = null }

    // ---- AI ----------------------------------------------------------------

    fun openAi() {
        aiOpen = true
        if (ai is AiState.Failed) ai = AiState.Idle
    }

    fun closeAi() {
        aiOpen = false
    }

    /**
     * 一键诊断：先刷新面板、跑插件声明的采集动作，再把检查结果 + 采集输出 + 最近失败任务的日志交给 AI。
     *
     * @param failedJob 从失败任务页点进来时带上，AI 会优先看它
     */
    fun diagnose(question: String?, failedJob: OpsJob? = null) {
        val h = host ?: return
        val p = plugin ?: return
        aiOpen = true
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            try {
                ai = AiState.Working("采集状态…")
                val panel = p.panel.refresh?.let(p::action)?.let { runner.check(h, p, it).report }?.also { report = it }
                val collected = p.ai.context?.let(p::action)?.let { a ->
                    ai = AiState.Working("采集日志…")
                    runner.check(h, p, a).report.log.joinToString("\n")
                }
                val failed = (failedJob ?: runner.jobs.value.firstOrNull {
                    it.host.id == h.id && it.plugin.id == p.id && it.state.value.phase == JobPhase.Failed
                })?.let { j ->
                    "动作：${j.action.label}，退出码 ${j.state.value.exitCode}\n" + j.state.value.report.log.takeLast(80).joinToString("\n")
                }
                val ctx = AiDiagnosis.Context(
                    hostLabel = "${h.name}（${h.endpoint}）${panel?.kv?.get("os")?.let { " · $it" }.orEmpty()}",
                    panel = panel,
                    collected = collected,
                    failedJob = failed,
                    question = question,
                )
                val cfg = aiStore.snapshot()
                if (!cfg.ready) {
                    ai = AiState.Manual(AiDiagnosis.clipboardPrompt(p, ctx))
                    return@launch
                }
                ai = AiState.Working("AI 分析中…")
                val reply = AiClient.chat(cfg, AiDiagnosis.systemPrompt(p), AiDiagnosis.userPrompt(ctx))
                ai = AiDiagnosis.parse(reply, p)?.let { AiState.Done(it) }
                    ?: AiState.Failed("AI 返回的内容不是约定的 JSON：${reply.take(300)}", AiDiagnosis.clipboardPrompt(p, ctx))
            } catch (e: SudoPasswordRequired) {
                ai = AiState.Idle
                askSudo { diagnose(question, failedJob) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ai = AiState.Failed(e.message ?: e.javaClass.simpleName, null)
            }
        }
    }

    /** 手动模式：把外部 AI 的回复贴回来。 */
    fun pasteAiReply(text: String): Boolean {
        val p = plugin ?: return false
        val advice = AiDiagnosis.parse(text, p) ?: return false
        ai = AiState.Done(advice)
        return true
    }

    fun resetAi() {
        aiJob?.cancel()
        ai = AiState.Idle
    }

    fun runAiStep(step: AiDiagnosis.Step) {
        when (step) {
            is AiDiagnosis.Step.PluginAction -> {
                aiOpen = false
                open(step.ref, origin = "ai")
            }
            is AiDiagnosis.Step.Command -> commandRequest = CommandRequest(step.title, step.command, Risk.max(step.risk, CommandRisk.classify(step.command)))
            is AiDiagnosis.Step.Note -> Unit
        }
    }

    fun dismissCommand() { commandRequest = null }

    /**
     * AI 给的命令在**新终端**里执行，不走侧通道：这是一条没人审过的命令，
     * 它跑出来的每一行都该让人看见；需要交互（sudo 密码、确认提示）时用户也能直接接手。
     * 同装 tmux 的理由（`HomeViewModel.installTmux`）。
     */
    fun runCommandInTerminal(): String? {
        val h = host ?: return null
        val c = commandRequest ?: return null
        commandRequest = null
        aiOpen = false
        return sessions.create(h, loginCommand = c.command).id
    }
}
