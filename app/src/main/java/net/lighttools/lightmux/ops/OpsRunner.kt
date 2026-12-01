package net.lighttools.lightmux.ops

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.lighttools.lightmux.data.Host
import net.lighttools.lightmux.ssh.ExecPool
import net.lighttools.lightmux.ssh.SshConnection
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** 需要 sudo 密码才能继续。UI 弹框要密码，交给 [OpsRunner.provideSudoPassword] 校验后重试。 */
class SudoPasswordRequired(val hostId: String) : IOException("sudo password required")

/** 远端返回了看不懂的东西（多半是登录 shell 的 profile 往 stdout 里打了字）。 */
class OpsProtocolException(message: String) : IOException(message)

/** 一次同步检查的结果。 */
data class CheckRun(val report: RunReport, val exitCode: Int) {
    val meaning get() = ExitMeaning.of(exitCode)
}

enum class JobPhase { Running, Succeeded, AlreadyDone, Precondition, Failed, Cancelled, Lost }

data class JobState(
    val report: RunReport = RunReport(),
    val phase: JobPhase = JobPhase.Running,
    val exitCode: Int? = null,
    /** 轮询暂时失败（断网、重连中）。任务本身在远端照跑，这只是「我们暂时看不见」。 */
    val reconnecting: Boolean = false,
    val error: String? = null,
) {
    val finished get() = phase != JobPhase.Running
}

/** 一个后台任务。活在 Application 作用域：离开面板、锁屏回来，任务和日志都还在。 */
class OpsJob(
    val id: String,
    val host: Host,
    val plugin: OpsPlugin,
    val action: OpsAction,
    val dryRun: Boolean,
    val paramSummary: List<Pair<String, String>>,
    val origin: String,
    val startedAt: Long = System.currentTimeMillis(),
) {
    internal val mutableState = MutableStateFlow(JobState())
    val state: StateFlow<JobState> = mutableState.asStateFlow()
    @Volatile internal var poller: Job? = null
}

/**
 * 运维插件的远端执行器。
 *
 * 检查（check）**同步**跑：几秒内出结果，跑完连任务目录一起删；
 * 动作（action）**后台**跑：setsid 脱离连接，App 按字节偏移轮询日志——
 * 断网、切后台、进程被杀都不影响远端的安装，重连后从断点续读，不丢行、不重复。
 */
class OpsRunner(
    private val execPool: ExecPool,
    private val plugins: PluginRepository,
    private val audit: OpsAudit,
    private val scope: CoroutineScope,
) {

    /** sudo 密码只放内存，进程结束即忘；**不落盘**——比起每次重启 App 输一次，被翻出来的代价大得多。 */
    private val sudoPasswords = ConcurrentHashMap<String, String>()

    /** (主机, 插件指纹) → 探测结果。uid、sudo 免密与否在一次 App 生命周期内基本不变，省掉每次刷新的一个来回。 */
    private val probes = ConcurrentHashMap<String, OpsShell.Probe>()

    private val _jobs = MutableStateFlow<List<OpsJob>>(emptyList())
    val jobs: StateFlow<List<OpsJob>> = _jobs.asStateFlow()

    private val random = SecureRandom()

    fun job(id: String): OpsJob? = _jobs.value.firstOrNull { it.id == id }

    fun hasSudoPassword(hostId: String) = sudoPasswords.containsKey(hostId)

    /** 校验并记住 sudo 密码。@return false = 密码不对 */
    suspend fun provideSudoPassword(host: Host, password: String): Boolean = withContext(Dispatchers.IO) {
        val conn = execPool.lease(host)
        val r = conn.execRaw(OpsShell.SUDO_CHECK, 20_000, (password + "\n").toByteArray())
        if (r.exitCode == 0) { sudoPasswords[host.id] = password; true } else false
    }

    // ---- 公共准备 ----------------------------------------------------------------

    private data class Prepared(val conn: SshConnection, val sudo: OpsShell.Sudo)

    private suspend fun prepare(host: Host, plugin: OpsPlugin, action: OpsAction): Prepared {
        val conn = execPool.lease(host)
        val key = "${host.id}/${plugin.fingerprint}"
        val probe = probes[key] ?: run {
            val r = conn.execRaw(OpsShell.probe(plugin), PROBE_TIMEOUT_MS, null)
            OpsShell.parseProbe(r.stdout.toString(Charsets.UTF_8))
                ?: throw OpsProtocolException("探测失败：" + r.stdout.toString(Charsets.UTF_8).take(300) + r.stderr.toString(Charsets.UTF_8).take(300))
        }
        if (!probe.staged) {
            val script = OpsShell.stageScript(plugin, plugins.lmLib, random)
            val r = conn.execRaw("sh -s", STAGE_TIMEOUT_MS, script.toByteArray())
            if (!r.stdout.toString(Charsets.UTF_8).contains("__LM_STAGED__")) {
                throw OpsProtocolException("下发插件失败（退出码 ${r.exitCode}）：" + r.stderr.toString(Charsets.UTF_8).take(500))
            }
        }
        probes[key] = probe.copy(staged = true)
        val sudo = when {
            !action.root || probe.isRoot -> OpsShell.Sudo.None
            probe.sudoNoPassword -> OpsShell.Sudo.NoPassword
            sudoPasswords.containsKey(host.id) -> OpsShell.Sudo.WithPassword
            else -> throw SudoPasswordRequired(host.id)
        }
        return Prepared(conn, sudo)
    }

    private fun stdinFor(host: Host, sudo: OpsShell.Sudo): ByteArray? =
        if (sudo == OpsShell.Sudo.WithPassword) (sudoPasswords[host.id].orEmpty() + "\n").toByteArray() else null

    private fun newJobId(prefix: String) =
        prefix + "-" + System.currentTimeMillis().toString(36) + "-" +
            ByteArray(3).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private suspend fun writeRun(conn: SshConnection, jobId: String, script: String) {
        val r = conn.execRaw(OpsShell.writeRunScript(jobId), WRITE_TIMEOUT_MS, script.toByteArray())
        if (!r.stdout.toString(Charsets.UTF_8).contains("__LM_WRITTEN__")) {
            throw OpsProtocolException("写入任务脚本失败：" + (r.stderr.toString(Charsets.UTF_8) + r.stdout.toString(Charsets.UTF_8)).take(500))
        }
    }

    /** 远端状态变了（插件目录被删、用户被移出 sudoers）时让下次重新探测。 */
    private fun forgetProbe(host: Host, plugin: OpsPlugin) {
        probes.remove("${host.id}/${plugin.fingerprint}")
    }

    // ---- 同步检查 ----------------------------------------------------------------

    suspend fun check(
        host: Host,
        plugin: OpsPlugin,
        action: OpsAction,
        values: Map<String, String> = ParamForm.initial(action.params),
    ): CheckRun = withContext(Dispatchers.IO) {
        try {
            val p = prepare(host, plugin, action)
            val jobId = newJobId("c")
            writeRun(p.conn, jobId, OpsShell.runScript(plugin, action, ParamForm.env(action.params, values), dryRun = false))
            val r = p.conn.execRaw(OpsShell.runSync(jobId, p.sudo), (action.timeoutSec + 15) * 1000L, stdinFor(host, p.sudo))
            val assembler = LineAssembler()
            val lines = assembler.feed(r.stdout) + assembler.flush()
            val report = RunReport().plusLines(lines + assembler.feed(r.stderr) + assembler.flush())
            // 97 = run.sh 找不到自己的目录，多半是插件目录被人删了：忘掉探测缓存，下次重新下发
            if (r.exitCode == 97 || report.log.any { it.contains("lm.sh") && it.contains("No such file") }) forgetProbe(host, plugin)
            CheckRun(report, r.exitCode)
        } catch (e: SudoPasswordRequired) {
            throw e
        } catch (e: IOException) {
            forgetProbe(host, plugin)
            throw e
        }
    }

    // ---- 后台任务 ----------------------------------------------------------------

    suspend fun start(
        host: Host,
        plugin: OpsPlugin,
        action: OpsAction,
        values: Map<String, String>,
        dryRun: Boolean,
        origin: String,
    ): OpsJob = withContext(Dispatchers.IO) {
        val p = try {
            prepare(host, plugin, action)
        } catch (e: IOException) {
            if (e !is SudoPasswordRequired) forgetProbe(host, plugin)
            throw e
        }
        val jobId = newJobId("j")
        writeRun(p.conn, jobId, OpsShell.runScript(plugin, action, ParamForm.env(action.params, values), dryRun))
        val r = p.conn.execRaw(OpsShell.launch(jobId, p.sudo), LAUNCH_TIMEOUT_MS, stdinFor(host, p.sudo))
        if (!r.stdout.toString(Charsets.UTF_8).contains("__LM_LAUNCHED__")) {
            throw OpsProtocolException("启动任务失败（退出码 ${r.exitCode}）：" + (r.stderr.toString(Charsets.UTF_8) + r.stdout.toString(Charsets.UTF_8)).take(500))
        }
        val job = OpsJob(jobId, host, plugin, action, dryRun, ParamForm.summary(action.params, values), origin)
        _jobs.update { (listOf(job) + it).take(MAX_JOBS) }
        job.poller = scope.launch(Dispatchers.IO) { pollLoop(job) }
        job
    }

    private suspend fun pollLoop(job: OpsJob) {
        var offset = 0L
        val assembler = LineAssembler()
        var failures = 0
        var missing = 0
        while (scope.isActive) {
            try {
                val conn = execPool.lease(job.host)
                val r = conn.execRaw(OpsShell.poll(job.id, offset), POLL_TIMEOUT_MS, null)
                val parsed = OpsShell.parsePoll(r.stdout) ?: throw OpsProtocolException("轮询输出无法识别")
                val (head, data) = parsed
                failures = 0
                offset += data.size
                val lines = assembler.feed(data)
                val more = data.size >= OpsShell.POLL_CHUNK
                job.mutableState.update { it.copy(report = it.report.plusLines(lines), reconnecting = false, error = null) }
                if (!head.exists) {
                    // 刚启动那一瞬不会出现；连续多次都不在 = 任务目录被清掉了
                    if (++missing >= 3) { finish(job, JobPhase.Lost, null, assembler); return }
                } else if (head.rc != null && !more) {
                    finish(job, phaseOf(head.rc), head.rc, assembler)
                    return
                } else if (!head.alive && head.rc == null && !more) {
                    // 进程没了却没留下 rc：被 kill -9、机器重启、OOM
                    finish(job, JobPhase.Lost, null, assembler)
                    return
                }
                delay(if (more || lines.isNotEmpty()) FAST_POLL_MS else POLL_MS)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failures++
                Log.w(TAG, "poll ${job.id} failed ($failures)", e)
                job.mutableState.update { it.copy(reconnecting = true, error = e.message) }
                // 退避到 15 秒封顶：手机网络恢复通常就在几秒内，太长的间隔会让用户以为卡死了
                delay((1000L shl failures.coerceAtMost(4)).coerceAtMost(15_000))
            }
        }
    }

    private fun phaseOf(rc: Int): JobPhase = when (rc) {
        143, 130 -> JobPhase.Cancelled
        else -> when (ExitMeaning.of(rc)) {
            ExitMeaning.Ok -> JobPhase.Succeeded
            ExitMeaning.AlreadyDone -> JobPhase.AlreadyDone
            ExitMeaning.Precondition -> JobPhase.Precondition
            ExitMeaning.Failed -> JobPhase.Failed
        }
    }

    private fun finish(job: OpsJob, phase: JobPhase, rc: Int?, assembler: LineAssembler) {
        job.mutableState.update {
            it.copy(report = it.report.plusLines(assembler.flush()), phase = phase, exitCode = rc, reconnecting = false)
        }
        audit.record(job, job.state.value)
    }

    /** 取消：向远端进程组发 TERM。轮询会看到 rc=143 并收尾，这里不直接改状态。 */
    suspend fun cancel(job: OpsJob) = withContext(Dispatchers.IO) {
        val sudo = when {
            !job.action.root -> OpsShell.Sudo.None
            else -> probes["${job.host.id}/${job.plugin.fingerprint}"]?.let { pr ->
                when {
                    pr.isRoot -> OpsShell.Sudo.None
                    pr.sudoNoPassword -> OpsShell.Sudo.NoPassword
                    else -> OpsShell.Sudo.WithPassword
                }
            } ?: OpsShell.Sudo.NoPassword
        }
        val conn = execPool.lease(job.host)
        conn.execRaw(OpsShell.cancel(job.id, sudo), LAUNCH_TIMEOUT_MS, stdinFor(job.host, sudo))
    }

    companion object {
        private const val TAG = "OpsRunner"
        private const val PROBE_TIMEOUT_MS = 15_000L
        private const val STAGE_TIMEOUT_MS = 60_000L
        private const val WRITE_TIMEOUT_MS = 20_000L
        private const val LAUNCH_TIMEOUT_MS = 20_000L
        private const val POLL_TIMEOUT_MS = 20_000L
        private const val POLL_MS = 1000L
        private const val FAST_POLL_MS = 250L
        private const val MAX_JOBS = 30
    }
}
