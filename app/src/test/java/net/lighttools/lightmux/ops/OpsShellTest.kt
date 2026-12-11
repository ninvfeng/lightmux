package net.lighttools.lightmux.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * 远端执行协议的集成测试：用本机真的 `/bin/sh` 扮演服务器，`HOME` 指到临时目录。
 *
 * 除了「经 SSH 传输」这一段，下发、同步检查、后台启动、按偏移轮询、取消、转义全是真跑的。
 * 这部分逻辑一半在 shell 里，纯看 Kotlin 字符串根本判断不了对错——Ubuntu 上的 /bin/sh 是 dash，
 * 正好也是最挑剔的那个 POSIX sh。
 */
class OpsShellTest {

    private lateinit var home: File

    private class Out(val code: Int, val stdout: ByteArray) {
        val text get() = String(stdout, Charsets.UTF_8)
    }

    @Before
    fun setUp() {
        assumeTrue("需要 /bin/sh", File("/bin/sh").canExecute())
        home = Files.createTempDirectory("lmops").toFile()
    }

    private fun sh(command: String, stdin: String? = null, timeoutSec: Long = 30): Out {
        val pb = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true)
        pb.environment()["HOME"] = home.absolutePath
        val p = pb.start()
        p.outputStream.use { if (stdin != null) it.write(stdin.toByteArray()) }
        val bytes = p.inputStream.readBytes()
        assertTrue("命令超时：$command", p.waitFor(timeoutSec, TimeUnit.SECONDS))
        return Out(p.exitValue(), bytes)
    }

    private fun plugin(scripts: Map<String, String>, actions: String): OpsPlugin =
        OpsTestSupport.parseOk(
            """{"schema":1,"id":"t.demo","name":"Demo","version":"1.0.0","actions":$actions,"files":${Json.stringify(scripts)}}"""
        )

    private fun stage(p: OpsPlugin) {
        val out = sh("sh -s", OpsShell.stageScript(p, OpsTestSupport.lmLib))
        assertTrue(out.text, out.text.contains("__LM_STAGED__"))
    }

    private fun runSync(p: OpsPlugin, action: String, env: Map<String, String> = emptyMap(), jobId: String = "c-1"): Out {
        val a = p.action(action)!!
        assertTrue(sh(OpsShell.writeRunScript(jobId), OpsShell.runScript(p, a, env, dryRun = false)).text.contains("__LM_WRITTEN__"))
        return sh(OpsShell.runSync(jobId, OpsShell.Sudo.None))
    }

    @Test
    fun `探测与下发：内容逐字节保留，旧版本被清理`() {
        val tricky = "echo \"\$HOME\" `date` 'q' \\ \n__LM_EOF_notreally__\nlast line without newline"
        val p1 = plugin(mapOf("scripts/a.sh" to tricky, "files/deep/x.conf" to "k=v\n"), """[{"id":"a","kind":"check","script":"scripts/a.sh"}]""")
        assertEquals(OpsShell.Probe(currentUid(), false, false).staged, OpsShell.parseProbe(sh(OpsShell.probe(p1)).text)!!.staged)
        stage(p1)
        assertTrue(OpsShell.parseProbe(sh(OpsShell.probe(p1)).text)!!.staged)
        val dir = File(home, ".lightmux/ops/plugins/${OpsShell.pluginDirName(p1)}")
        assertEquals("$tricky\n", File(dir, "scripts/a.sh").readText())
        assertEquals("k=v\n", File(dir, "files/deep/x.conf").readText())
        assertTrue(File(dir, "lm.sh").exists())

        val p2 = plugin(mapOf("scripts/a.sh" to "echo v2\n"), """[{"id":"a","kind":"check","script":"scripts/a.sh"}]""")
        stage(p2)
        assertFalse("旧版本应被清理", dir.exists())
        assertTrue(File(home, ".lightmux/ops/plugins/${OpsShell.pluginDirName(p2)}").exists())
    }

    @Test
    fun `同步检查：参数原样到达、事件可解析、退出码透传、现场清理干净`() {
        val nasty = "a'b\"c \$HOME `id` \\n 中文\n第二行"
        val p = plugin(
            mapOf("scripts/s.sh" to "lm_kv v \"\$LM_PARAM_X\"\nlm_check warn c1 \"标题\" \"tab\there \\\\ \\\"q\\\"\" fixit \"修\" name=\"\$LM_PARAM_X\"\nlm_row t a=1 b=\"x y\"\nexit 10\n"),
            """[{"id":"s","kind":"check","script":"scripts/s.sh","params":[{"id":"x"}]}]""",
        )
        stage(p)
        val out = runSync(p, "s", mapOf("LM_PARAM_X" to nasty))
        assertEquals(10, out.code)
        val r = RunReport().plusLines(out.text.lines())
        assertEquals(nasty, r.kv["v"])
        val c = r.checks.single()
        assertEquals("warn", c.status)
        assertEquals("tab here \\ \"q\"", c.detail)
        assertEquals(ActionRef("fixit", "修", mapOf("name" to nasty)), c.fix)
        assertEquals(listOf(mapOf("a" to "1", "b" to "x y")), r.tables["t"])
        assertFalse("同步检查结束后任务目录应删除", File(home, ".lightmux/ops/jobs/c-1").exists())
    }

    @Test
    fun `run_sh 启动即自删，密码不落盘`() {
        val p = plugin(mapOf("scripts/s.sh" to "ls \"\$LM_JOB_DIR\"; sleep 1\n"), """[{"id":"s","script":"scripts/s.sh"}]""")
        stage(p)
        val a = p.action("s")!!
        sh(OpsShell.writeRunScript("j-pw"), OpsShell.runScript(p, a, mapOf("LM_PARAM_PW" to "TopSecret!"), false))
        assertTrue(sh(OpsShell.launch("j-pw", OpsShell.Sudo.None)).text.contains("__LM_LAUNCHED__"))
        val job = File(home, ".lightmux/ops/jobs/j-pw")
        waitRc(job)
        assertFalse(File(job, "run.sh").exists())
        job.walkTopDown().filter { it.isFile }.forEach { assertFalse(it.path, it.readText().contains("TopSecret!")) }
        assertFalse("日志里不该列出 run.sh", File(job, "log").readText().contains("run.sh"))
    }

    @Test
    fun `后台任务：大输出跨多次轮询不丢行不重行，rc 正确`() {
        // 每行 ~20 字节 × 30000 行 ≈ 600KB，超过单次轮询上限（256KB），必须靠偏移续读
        val p = plugin(
            mapOf("scripts/big.sh" to "lm_step 开始\ni=0\nwhile [ \$i -lt 30000 ]; do echo \"行 \$i ________\"; i=\$((i+1)); done\nlm_result ok 完成\nexit 0\n"),
            """[{"id":"big","script":"scripts/big.sh"}]""",
        )
        stage(p)
        sh(OpsShell.writeRunScript("j-big"), OpsShell.runScript(p, p.action("big")!!, emptyMap(), false))
        sh(OpsShell.launch("j-big", OpsShell.Sudo.None))
        var offset = 0L
        val asm = LineAssembler()
        var report = RunReport()
        val raw = mutableListOf<String>()
        var rc: Int? = null
        var polls = 0
        while (rc == null && polls++ < 500) {
            val (head, data) = OpsShell.parsePoll(sh(OpsShell.poll("j-big", offset)).stdout)!!
            offset += data.size
            asm.feed(data).also { raw += it; report = report.plusLines(it) }
            if (head.rc != null && data.size < OpsShell.POLL_CHUNK) rc = head.rc else if (data.isEmpty()) Thread.sleep(100)
        }
        asm.flush().also { raw += it; report = report.plusLines(it) }
        assertEquals(0, rc)
        assertTrue("应该跨了多次轮询", polls > 2)
        // 用原始行计数：RunReport 的日志有行数上限，本来就只留尾部
        val lines = raw.filter { it.startsWith("行 ") }
        assertEquals(30000, lines.size)
        lines.forEachIndexed { i, l -> assertEquals("行 $i ________", l) }
        assertEquals(listOf("开始"), report.steps)
        assertEquals("完成", report.result!!.message)
    }

    @Test
    fun `取消：整个进程组收到 TERM，rc 为 143`() {
        val p = plugin(mapOf("scripts/slow.sh" to "echo started\nsleep 30\necho never\n"), """[{"id":"slow","script":"scripts/slow.sh"}]""")
        stage(p)
        sh(OpsShell.writeRunScript("j-c"), OpsShell.runScript(p, p.action("slow")!!, emptyMap(), false))
        sh(OpsShell.launch("j-c", OpsShell.Sudo.None))
        val job = File(home, ".lightmux/ops/jobs/j-c")
        val deadline = System.currentTimeMillis() + 5000
        while (!File(job, "log").let { it.exists() && it.readText().contains("started") } && System.currentTimeMillis() < deadline) Thread.sleep(50)
        sh(OpsShell.cancel("j-c", OpsShell.Sudo.None))
        assertEquals(143, waitRc(job))
        assertFalse(File(job, "log").readText().contains("never"))
        val (head, _) = OpsShell.parsePoll(sh(OpsShell.poll("j-c", 0)).stdout)!!
        assertFalse(head.alive)
    }

    @Test
    fun `预演标志与 lm_run`() {
        val p = plugin(mapOf("scripts/d.sh" to "lm_run touch \"\$LM_JOB_DIR/made\"\n[ -f \"\$LM_JOB_DIR/made\" ] && echo MADE || echo SKIPPED\n"), """[{"id":"d","script":"scripts/d.sh"}]""")
        stage(p)
        sh(OpsShell.writeRunScript("j-d"), OpsShell.runScript(p, p.action("d")!!, emptyMap(), dryRun = true))
        sh(OpsShell.launch("j-d", OpsShell.Sudo.None))
        val job = File(home, ".lightmux/ops/jobs/j-d")
        assertEquals(0, waitRc(job))
        val log = File(job, "log").readText()
        assertTrue(log, log.contains("+ touch") && log.contains("SKIPPED"))
    }

    @Test
    fun `登录脚本往 stdout 打字也不影响轮询解析`() {
        val raw = "Welcome banner\n${OpsShell.POLL_MARK}1:0:1\nlog-bytes".toByteArray()
        val (head, data) = OpsShell.parsePoll(raw)!!
        assertEquals(0, head.rc)
        assertEquals("log-bytes", String(data))
    }

    @Test
    fun `轮询不存在的任务`() {
        val (head, data) = OpsShell.parsePoll(sh(OpsShell.poll("j-none", 0)).stdout)!!
        assertFalse(head.exists)
        assertEquals(null, head.rc)
        assertEquals(0, data.size)
    }

    @Test
    fun `lm_detect 在本机能识别出结果`() {
        val out = sh(". /dev/stdin; printf '%s|%s|%s' \"\$LM_OS_FAMILY\" \"\$LM_ARCH\" \"\$LM_INIT\"", OpsTestSupport.lmLib)
        val parts = out.text.split('|')
        assertEquals(3, parts.size)
        assertTrue(parts[1].isNotBlank())
    }

    private fun waitRc(job: File): Int {
        val rc = File(job, "rc")
        val deadline = System.currentTimeMillis() + 20_000
        while (!rc.exists() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertNotNull("任务没有结束", rc.takeIf { it.exists() })
        return rc.readText().trim().toInt()
    }

    private fun currentUid(): Int = sh("id -u").text.trim().toInt()
}

/** 内置插件与开发提示词的护栏：它们是给用户和 AI 的「标准答案」，必须永远能导入、能跑。 */
class BuiltinAndPromptTest {

    @Test
    fun `内置插件全部通过校验且支持单文件导出往返`() {
        assertTrue(PluginRepository.BUILTIN_IDS.containsAll(listOf("docker", "compose", "nginx", "syshealth", "mysql", "redis")))
        PluginRepository.BUILTIN_IDS.forEach { id ->
            val p = OpsTestSupport.builtin(id)
            val raw = OpsTestSupport.readDir(File(OpsTestSupport.assets, "ops/plugins/$id")).toMutableMap()
            val manifest = raw.remove(PluginParser.MANIFEST)!!
            val single = PluginPackage.toSingleFileJson(manifest, raw)
            val roundTrip = OpsTestSupport.parseOk(single)
            assertEquals(p.id, roundTrip.id)
            assertEquals(p.actions.size, roundTrip.actions.size)
            assertEquals(p.files.keys, roundTrip.files.keys)
        }
    }

    @Test
    fun `全部内置插件：脚本里引用的修复动作都存在，参数都声明过`() {
        // lm_check <status> <id> "<title>" "<detail>" <fix> "<label>" [k=v...]（参数只在同一行内找，别把下一行的赋值当成参数）
        val fix = Regex("""lm_check\s+\S+\s+\S+\s+"[^"]*"\s+"[^"]*"\s+([a-z_]+)\s+"[^"]*"((?:[ \t]+[a-z_]+=\S+)*)""")
        PluginRepository.BUILTIN_IDS.forEach { id ->
            val p = OpsTestSupport.builtin(id)
            var found = 0
            p.files.filterKeys { it.endsWith(".sh") }.forEach { (path, text) ->
                fix.findAll(text).forEach { m ->
                    found++
                    val action = p.action(m.groupValues[1])
                    assertNotNull("$id/$path 引用了不存在的动作 ${m.groupValues[1]}", action)
                    m.groupValues[2].trim().split(Regex("\\s+")).filter { it.isNotBlank() }.map { it.substringBefore('=') }.forEach { k ->
                        assertTrue("$id/$path：动作 ${action!!.id} 没有参数 $k", action.params.any { it.id == k })
                    }
                }
            }
            assertTrue("$id 应至少声明几处一键修复动作", found >= 3)
        }
    }

    @Test
    fun `全部内置插件脚本语法检查`() {
        assumeTrue(File("/bin/sh").canExecute())
        PluginRepository.BUILTIN_IDS.forEach { id ->
            val p = OpsTestSupport.builtin(id)
            p.files.filterKeys { it.endsWith(".sh") }.forEach { (path, text) ->
                val proc = ProcessBuilder("/bin/sh", "-n").redirectErrorStream(true).start()
                proc.outputStream.use { it.write(text.toByteArray()) }
                val out = String(proc.inputStream.readBytes())
                assertEquals("$id/$path: $out", 0, proc.waitFor())
            }
        }
    }

    @Test
    fun `内置插件状态脚本在真实 sh 下可执行并输出结构化事件`() {
        assumeTrue(File("/bin/sh").canExecute())
        val home = Files.createTempDirectory("lmops-builtin").toFile()
        fun runStatus(id: String): RunReport {
            val p = OpsTestSupport.builtin(id)
            fun exec(cmd: String, stdin: String? = null): Pair<Int, String> {
                val pb = ProcessBuilder("/bin/sh", "-c", cmd).redirectErrorStream(true)
                pb.environment()["HOME"] = home.absolutePath
                val proc = pb.start()
                proc.outputStream.use { if (stdin != null) it.write(stdin.toByteArray()) }
                val txt = String(proc.inputStream.readBytes(), Charsets.UTF_8)
                assertTrue(proc.waitFor(30, TimeUnit.SECONDS))
                return proc.exitValue() to txt
            }
            val (_, staged) = exec("sh -s", OpsShell.stageScript(p, OpsTestSupport.lmLib))
            assertTrue(staged, staged.contains("__LM_STAGED__"))
            val jobId = "chk-$id"
            val (_, written) = exec(OpsShell.writeRunScript(jobId), OpsShell.runScript(p, p.action("status")!!, emptyMap(), false))
            assertTrue(written, written.contains("__LM_WRITTEN__"))
            val (code, out) = exec(OpsShell.runSync(jobId, OpsShell.Sudo.None))
            assertEquals("$id status 退出码非 0：$out", 0, code)
            // 不应出现解析失败的 __LM_EV__ 原始行
            val report = RunReport().plusLines(out.lines())
            assertTrue("$id 出现无法解析的事件行：${report.log.filter { it.startsWith("__LM_EV__:") }}", report.log.none { it.startsWith("__LM_EV__:") })
            return report
        }

        val sysReport = runStatus("syshealth")
        assertTrue(sysReport.kv.containsKey("load"))
        assertTrue(sysReport.kv.containsKey("mem_used"))
        assertTrue(sysReport.kv.containsKey("disk_used"))
        assertTrue(sysReport.checks.isNotEmpty())

        val ngReport = runStatus("nginx")
        assertTrue(ngReport.kv.containsKey("version"))
        assertTrue(ngReport.checks.isNotEmpty())

        // MySQL / Redis：本机没装时必须走 lm_absent（巡检归为未部署），装了则要采到版本与部署形态
        listOf("mysql", "redis").forEach { id ->
            val r = runStatus(id)
            assertTrue("$id 缺少部署形态", r.kv.containsKey("mode"))
            assertTrue("$id 既没声明未部署，也没采到版本：${r.kv}", r.kv.containsKey(Inspection.ABSENT_KEY) || r.kv.containsKey("version"))
            assertTrue(r.checks.isNotEmpty())
            val outcome = Inspection.outcomeOf(r, 0, null)
            assertTrue("$id 结论 $outcome", outcome != Inspection.Outcome.RunError)
        }

        // Docker Compose：自动发现、输出关键 kv，无 Docker/Compose 或无项目时不报错
        val cmpReport = runStatus("compose")
        assertTrue(cmpReport.kv.containsKey("compose_version"))
        assertTrue(cmpReport.kv.containsKey("stacks_total"))
        assertTrue(cmpReport.checks.isNotEmpty())
        assertTrue(Inspection.outcomeOf(cmpReport, 0, null) != Inspection.Outcome.RunError)
    }

    @Test
    fun `lm_absent 输出未部署标记，内置插件的未安装分支都调用了它`() {
        assumeTrue(File("/bin/sh").canExecute())
        val proc = ProcessBuilder("/bin/sh", "-c", OpsTestSupport.lmLib + "\nlm_absent \"未检测到 X\"\nlm_absent\n").redirectErrorStream(true).start()
        val out = String(proc.inputStream.readBytes(), Charsets.UTF_8)
        assertEquals(0, proc.waitFor())
        val r = RunReport().plusLines(out.lines())
        assertEquals("未部署", r.kv[Inspection.ABSENT_KEY])
        assertTrue(out.contains("未检测到 X"))
        listOf("docker", "compose", "nginx", "mysql", "redis").forEach { id ->
            assertTrue("$id 的 status 没有调用 lm_absent", OpsTestSupport.builtin(id).files.getValue("scripts/status.sh").contains("lm_absent "))
        }
    }

    @Test
    fun `Docker Compose 插件：动作风险与预演配置符合规范`() {
        val p = OpsTestSupport.builtin("compose")
        assertEquals(Risk.Danger, p.action("down")!!.risk)
        assertTrue(p.action("down")!!.dryRun)
        assertTrue(p.action("down")!!.confirm.isNotBlank())
        listOf("up", "restart", "pull_recreate").forEach { id ->
            val a = p.action(id)
            assertNotNull("compose 缺少 $id", a)
            assertEquals(Risk.Change, a!!.risk)
            assertTrue("compose/$id 应支持 dryRun", a.dryRun)
        }
        listOf("status", "collect", "logs", "config_check").forEach { id ->
            val a = p.action(id)
            assertNotNull("compose 缺少 $id", a)
            assertEquals("compose/$id 必须只读", Risk.Read, a!!.risk)
        }
        assertEquals("collect", p.ai.context)
        assertTrue(p.ai.hint.isNotBlank())
    }

    @Test
    fun `MySQL 与 Redis 插件：自动识别两种部署形态，高危操作标 danger`() {
        listOf("mysql", "redis").forEach { id ->
            val p = OpsTestSupport.builtin(id)
            val common = p.files.getValue("scripts/common.sh")
            assertTrue("$id 应支持 Docker 容器", common.contains("docker exec"))
            assertTrue("$id 应支持 systemd", common.contains("systemctl"))
            assertEquals(Risk.Danger, p.action("restart")!!.risk)
            assertTrue(p.action("restart")!!.dryRun)
            assertTrue(p.action("restart")!!.confirm.isNotBlank())
            listOf("status", "collect", "security_audit", "config_check", "logs").forEach { a ->
                val action = p.action(a)
                assertNotNull("$id 缺少 $a", action)
                assertEquals("$id/$a 必须只读", Risk.Read, action!!.risk)
            }
            assertEquals(ParamType.Password, p.action("set_credentials")!!.params.first { it.id == "password" }.type)
            assertNotNull(p.ai.context)
            // 密码绝不能出现在命令行参数上
            assertFalse("$id 不应用 -p 传密码", Regex("""(mysql|redis-cli)[^\n]*\s-(p|a)\s*"\$""").containsMatchIn(p.files.values.joinToString("\n")))
        }
    }

    @Test
    fun `开发提示词里的完整示例与插件集示例可以直接导入`() {
        val prompt = File(OpsTestSupport.assets, "ops/dev-prompt.md").readText()
        val blocks = Regex("```json\\n(\\{.*?\\n})\\n```", RegexOption.DOT_MATCHES_ALL).findAll(prompt).toList()
        assertTrue("提示词里应包含单插件示例与插件集示例", blocks.size >= 2)
        val plugin = OpsTestSupport.parseOk(blocks[0].groupValues[1])
        assertTrue(plugin.panel.sections.size >= 4)
        assertNotNull(plugin.ai.context)

        val bundleRes = PluginBundle.parse(blocks[1].groupValues[1], baseUrl = "https://ops.acme.local/plugins/bundle.json")
        assertTrue("插件集示例解析失败：$bundleRes", bundleRes is PluginBundle.ParseResult.Ok)
        assertTrue((bundleRes as PluginBundle.ParseResult.Ok).spec.entries.size >= 2)
    }

    @Test
    fun `开发提示词覆盖 lm_sh 的全部公开函数与全部区块类型`() {
        val prompt = File(OpsTestSupport.assets, "ops/dev-prompt.md").readText()
        val functions = Regex("""^(lm_[a-z_]+)\(\)""", RegexOption.MULTILINE).findAll(OpsTestSupport.lmLib).map { it.groupValues[1] }.toList()
        assertTrue(functions.size >= 10)
        functions.filter { it != "lm_detect" && !it.startsWith("lm__") }.forEach { assertTrue("提示词没有写 $it", prompt.contains(it)) }
        listOf("stats", "checks", "table", "actions", "text").forEach { assertTrue(prompt.contains("`$it`")) }
        ParamType.entries.forEach { assertTrue("提示词没写参数类型 ${it.id}", prompt.contains("`${it.id}`")) }
    }

}
