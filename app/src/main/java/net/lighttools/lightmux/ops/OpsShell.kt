package net.lighttools.lightmux.ops

import java.security.SecureRandom

/**
 * 远端执行用到的全部 shell 文本。纯字符串拼装，不碰网络——这样每一条都能在本机
 * 用真的 `/bin/sh` 跑一遍做单测（见 `OpsShellTest`），而远端执行恰恰是这套子系统里
 * 最容易「看着对、一跑就错」的部分。
 *
 * 远端目录（登录用户的家目录下，不需要 root 就能建）：
 * ```
 * ~/.lightmux/ops/
 *   plugins/<id>@<指纹>/   插件文件 + lm.sh，指纹不变就不重复下发
 *   jobs/<jobId>/           run.sh（启动即自删）· log · rc · pid · backup/
 * ```
 * 插件目录用 `@` 分隔指纹：id 里不允许出现 `@`，清理旧版本时的 `<id>@*` 才不会误删
 * 名字以它开头的另一个插件（`docker` 与 `docker-tools`）。
 */
object OpsShell {

    const val BASE = "\$HOME/.lightmux/ops"
    const val PROBE_MARK = "__LM_PROBE__:"
    const val POLL_MARK = "__LM_POLL__:"
    /** 单次轮询最多取这么多字节，`apt-get` 刷屏时也不会一口吞下几 MB。 */
    const val POLL_CHUNK = 256 * 1024
    /** 远端最多保留这么多个任务目录。 */
    const val KEEP_JOBS = 30

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun pluginDirName(plugin: OpsPlugin) = "${plugin.id}@${plugin.fingerprint}"

    private fun pluginDir(plugin: OpsPlugin) = "$BASE/plugins/${pluginDirName(plugin)}"

    fun jobDir(jobId: String) = "$BASE/jobs/$jobId"

    // ---- 探测 ----------------------------------------------------------------

    /** 一次 exec 拿到：uid、sudo 是否免密、插件是否已下发。 */
    fun probe(plugin: OpsPlugin): String =
        "D=\"${pluginDir(plugin)}\"; " +
            "printf '$PROBE_MARK%s:%s:%s\\n' \"\$(id -u)\" " +
            "\"\$(sudo -n true >/dev/null 2>&1 && echo 1 || echo 0)\" " +
            "\"\$([ -f \"\$D/.ok\" ] && echo 1 || echo 0)\""

    data class Probe(val uid: Int, val sudoNoPassword: Boolean, val staged: Boolean) {
        val isRoot get() = uid == 0
    }

    fun parseProbe(output: String): Probe? {
        val line = output.lineSequence().firstOrNull { it.startsWith(PROBE_MARK) } ?: return null
        val parts = line.removePrefix(PROBE_MARK).trim().split(':')
        if (parts.size != 3) return null
        val uid = parts[0].toIntOrNull() ?: return null
        return Probe(uid, parts[1] == "1", parts[2] == "1")
    }

    // ---- 下发插件 --------------------------------------------------------------

    /**
     * 下发插件的脚本，经 stdin 喂给 `sh -s`。
     *
     * 走 stdin 不走命令行：命令行受 SSH 包大小限制（几十 KB），而且会出现在 `ps` 里。
     * 先写临时目录再整体 `mv`：传到一半断线不会留下一个「有 .ok 却缺文件」的半成品。
     */
    fun stageScript(plugin: OpsPlugin, lmLib: String, random: SecureRandom = SecureRandom()): String {
        val files = plugin.files + ("lm.sh" to lmLib)
        val delimiter = delimiterFor(files.values, random)
        val dirs = files.keys.mapNotNull { it.substringBeforeLast('/', "").ifEmpty { null } }.toSortedSet()
        return buildString {
            append("set -e\n")
            append("umask 077\n")
            append("B=\"$BASE\"\n")
            append("D=\"\$B/plugins/${pluginDirName(plugin)}\"\n")
            append("T=\"\$D.tmp.\$\$\"\n")
            append("mkdir -p \"\$B/plugins\" \"\$B/jobs\"\n")
            append("rm -rf \"\$T\"; mkdir -p \"\$T\"\n")
            dirs.forEach { append("mkdir -p \"\$T/$it\"\n") }
            files.forEach { (path, content) ->
                append("cat > \"\$T/$path\" <<'$delimiter'\n")
                append(content)
                if (!content.endsWith("\n")) append('\n')
                append("$delimiter\n")
            }
            append("rm -rf \"\$D\"; mv \"\$T\" \"\$D\"; : > \"\$D/.ok\"\n")
            // 同一插件的旧版本没用了；别的插件不动
            append("for o in \"\$B/plugins/${plugin.id}@\"*; do [ \"\$o\" = \"\$D\" ] || rm -rf \"\$o\"; done\n")
            append("echo __LM_STAGED__\n")
        }
    }

    /** heredoc 结束符必须不与任何文件的某一行相同，否则文件会在那一行被截断。 */
    private fun delimiterFor(contents: Collection<String>, random: SecureRandom): String {
        while (true) {
            val tag = "__LM_EOF_" + ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) } + "__"
            if (contents.none { c -> c.lineSequence().any { it == tag } }) return tag
        }
    }

    // ---- 任务 ------------------------------------------------------------------

    /**
     * 任务的入口脚本 run.sh。
     *
     * - **启动后立刻自删**：密码类参数写在这里，跑起来以后磁盘上就不该再有它。
     * - 目录全部从自身位置推出来，不依赖 `$HOME`：经 sudo 切到 root 后 `$HOME` 会变成 `/root`。
     * - 结束时写 rc 文件（先写 .tmp 再 mv，读的一方不会读到半截）；被 TERM/INT 时写 143/130。
     * - 有 `timeout` 就用它兜住动作超时，没有就靠 App 端的超时与取消。
     */
    fun runScript(
        plugin: OpsPlugin,
        action: OpsAction,
        env: Map<String, String>,
        dryRun: Boolean,
    ): String = buildString {
        append("#!/bin/sh\n")
        append("LM_JOB_DIR=\$(cd \"\$(dirname \"\$0\")\" && pwd) || exit 97\n")
        append("rm -f \"\$0\"\n")
        append("LM_BASE=\$(dirname \"\$(dirname \"\$LM_JOB_DIR\")\")\n")
        append("LM_PLUGIN_DIR=\"\$LM_BASE/plugins/${pluginDirName(plugin)}\"\n")
        append("LM_LIB=\"\$LM_PLUGIN_DIR/lm.sh\"\n")
        append("LM_SCRIPT=\"\$LM_PLUGIN_DIR/${action.script}\"\n")
        append("LM_PLUGIN_ID=${quote(plugin.id)}\n")
        append("LM_ACTION=${quote(action.id)}\n")
        append("LM_DRY_RUN=${if (dryRun) 1 else 0}\n")
        append("export LM_JOB_DIR LM_BASE LM_PLUGIN_DIR LM_LIB LM_SCRIPT LM_PLUGIN_ID LM_ACTION LM_DRY_RUN\n")
        env.toSortedMap().forEach { (k, v) ->
            require(ENV_NAME.matches(k)) { "bad env name $k" }
            append("$k=${quote(v)}\nexport $k\n")
        }
        append("lm__done() { echo \"\$1\" > \"\$LM_JOB_DIR/rc.tmp\" && mv \"\$LM_JOB_DIR/rc.tmp\" \"\$LM_JOB_DIR/rc\"; }\n")
        // 取消要显式转发给子进程：GNU timeout 会把自己放进新的进程组，发给任务进程组的 TERM 到不了它。
        // 动作放后台 + wait 也是为了让 trap 立刻生效——前台子进程跑着时，sh 要等它结束才执行 trap。
        append("lm__child=\n")
        append("lm__stop() { [ -n \"\$lm__child\" ] && kill -TERM \"\$lm__child\" 2>/dev/null; lm__done \"\$1\"; exit \"\$1\"; }\n")
        append("trap 'lm__stop 143' TERM\n")
        append("trap 'lm__stop 130' INT\n")
        append("cd \"\$LM_JOB_DIR\" || exit 97\n")
        val shell = plugin.shell
        val body = "'. \"\$LM_LIB\" && . \"\$LM_SCRIPT\"'"
        append("if command -v timeout >/dev/null 2>&1; then\n")
        append("  timeout ${action.timeoutSec} $shell -c $body &\n")
        append("else\n")
        append("  $shell -c $body &\n")
        append("fi\n")
        append("lm__child=\$!\n")
        append("wait \"\$lm__child\"\n")
        append("rc=\$?\n")
        append("lm__done \$rc\n")
        append("exit \$rc\n")
    }

    private val ENV_NAME = Regex("^[A-Z_][A-Z0-9_]*$")

    /** 写 run.sh：内容走 stdin。顺手清掉过旧的任务目录（尽力而为，root 写下的东西删不掉就算了）。 */
    fun writeRunScript(jobId: String): String =
        "set -e; umask 077; J=\"${jobDir(jobId)}\"; mkdir -p \"\$J\"; cat > \"\$J/run.sh\"; chmod 700 \"\$J/run.sh\"; " +
            "cd \"$BASE/jobs\" && ls -1t | tail -n +${KEEP_JOBS + 1} | while read -r d; do rm -rf \"./\$d\" 2>/dev/null || true; done; " +
            "echo __LM_WRITTEN__"

    /**
     * 提权前缀。密码永远从 stdin 进（`-S`），提示语置空（`-p ''`）免得混进输出。
     * 不把密码拼进命令行：那会出现在远端的 `ps` 和审计日志里。
     */
    enum class Sudo(val prefix: String) {
        None(""),
        NoPassword("sudo -n "),
        WithPassword("sudo -S -p '' "),
    }

    /** 验证 sudo 密码（stdin 喂密码）。退出码 0 = 对。 */
    const val SUDO_CHECK = "sudo -S -p '' true"

    /**
     * 同步执行（检查类动作）：跑完、带着退出码返回，之后连任务目录一起删掉。
     * 删除和执行同一个身份，root 跑出来的文件 root 自己删。
     */
    fun runSync(jobId: String, sudo: Sudo): String =
        "J=\"${jobDir(jobId)}\"; ${sudo.prefix}sh -c 'cd \"\$1\" && sh ./run.sh 2>&1; rc=\$?; cd / && rm -rf \"\$1\"; exit \$rc' _ \"\$J\""

    /**
     * 后台启动（动作类）：setsid + nohup 脱离这条 SSH 连接。
     *
     * 这是手机运维最要紧的一条：直接在 exec channel 里同步跑的话，`apt-get` 跑到一半手机断网，
     * 进程被 SIGHUP 带走，dpkg 锁留在那里——现场最难收拾的就是这种半截状态。
     */
    fun launch(jobId: String, sudo: Sudo): String =
        // umask 022：日志由 root 写出时登录用户也得读得到（任务目录本身是 700，外人仍然进不来）
        "J=\"${jobDir(jobId)}\"; cd \"\$J\" && ${sudo.prefix}sh -c 'umask 022; " +
            "S=; command -v setsid >/dev/null 2>&1 && S=setsid; " +
            "\$S nohup sh ./run.sh > ./log 2>&1 < /dev/null & echo \$! > ./pid' && echo __LM_LAUNCHED__"

    /**
     * 轮询：首行 `__LM_POLL__:<存活>:<rc>:<目录在>`，其后是从 [offset] 起的日志字节。
     *
     * 顺序有讲究：先看进程活不活、再读 rc、最后读日志。反过来的话，进程恰好在两步之间写完 rc 退出，
     * 就会被误判成「没有 rc 却已经死了」= 异常中断。rc 存在时日志一定已经写完。
     */
    fun poll(jobId: String, offset: Long): String =
        "J=\"${jobDir(jobId)}\"; P=\$(cat \"\$J/pid\" 2>/dev/null); " +
            "A=0; [ -n \"\$P\" ] && [ -d \"/proc/\$P\" ] && A=1; " +
            "R=\$(cat \"\$J/rc\" 2>/dev/null); E=0; [ -d \"\$J\" ] && E=1; " +
            "printf '$POLL_MARK%s:%s:%s\\n' \"\$A\" \"\$R\" \"\$E\"; " +
            "tail -c +${offset + 1} \"\$J/log\" 2>/dev/null | head -c $POLL_CHUNK"

    data class PollHead(val alive: Boolean, val rc: Int?, val exists: Boolean)

    /** 拆出首行与其后的日志字节。首行认不出来返回 null（输出被别的东西污染了，下一轮再试）。 */
    fun parsePoll(raw: ByteArray): Pair<PollHead, ByteArray>? {
        // 不要求标记在第一行：有的服务器 .bashrc 在非交互 SSH 下也往 stdout 打字（bash 被 sshd 拉起时会读它）
        val mark = POLL_MARK.toByteArray()
        val start = (0..raw.size - mark.size).firstOrNull { i -> mark.indices.all { raw[i + it] == mark[it] } } ?: return null
        val nl = (start until raw.size).firstOrNull { raw[it] == '\n'.code.toByte() } ?: return null
        val head = String(raw, start, nl - start, Charsets.UTF_8)
        val parts = head.removePrefix(POLL_MARK).split(':')
        if (parts.size != 3) return null
        return PollHead(parts[0] == "1", parts[1].trim().toIntOrNull(), parts[2] == "1") to
            raw.copyOfRange(nl + 1, raw.size)
    }

    /** 取消：向整个进程组发 TERM（setsid 之后 pgid = pid），没有进程组时退回只杀它自己。 */
    fun cancel(jobId: String, sudo: Sudo): String =
        "J=\"${jobDir(jobId)}\"; P=\$(cat \"\$J/pid\" 2>/dev/null); [ -n \"\$P\" ] || exit 0; " +
            "${sudo.prefix}sh -c 'kill -TERM -\"\$1\" 2>/dev/null || kill -TERM \"\$1\"' _ \"\$P\""
}
