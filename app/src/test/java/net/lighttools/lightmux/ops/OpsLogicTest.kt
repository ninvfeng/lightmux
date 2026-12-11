package net.lighttools.lightmux.ops

import net.lighttools.lightmux.ops.OpsTestSupport.issues
import net.lighttools.lightmux.ops.OpsTestSupport.minimal
import net.lighttools.lightmux.ops.OpsTestSupport.parseOk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class JsonTest {

    @Test
    fun `往返保持类型与转义`() {
        val src = mapOf(
            "s" to "引号\" 反斜杠\\ 换行\n 制表\t 控制\u0001",
            "n" to 42L, "d" to 1.5, "b" to true, "null" to null,
            "list" to listOf(1L, "x", mapOf("k" to "v")),
        )
        assertEquals(src, Json.parse(Json.stringify(src)))
    }

    @Test
    fun `unicode 转义与科学计数`() {
        val m = Json.parseObject("""{"a":"中文","e":1e3,"neg":-7}""")
        assertEquals("中文", m["a"])
        assertEquals(1000.0, m["e"])
        assertEquals(-7L, m["neg"])
    }

    @Test(expected = Json.ParseException::class)
    fun `尾随垃圾报错`() { Json.parse("""{"a":1} x""") }

    @Test(expected = Json.ParseException::class)
    fun `嵌套过深报错而不是栈溢出`() { Json.parse("[".repeat(10_000) + "]".repeat(10_000)) }

    @Test
    fun `整数值的浮点写成整数`() {
        assertEquals("""{"a":3}""", Json.stringify(mapOf("a" to 3.0)))
    }
}

class PluginParserTest {

    @Test
    fun `最小插件解析成功且默认值正确`() {
        val p = parseOk(minimal())
        val a = p.action("status")!!
        assertEquals(ActionKind.Check, a.kind)
        assertEquals(Risk.Read, a.risk)
        assertEquals(60, a.timeoutSec)
        assertEquals("sh", p.shell)
        assertFalse(a.root)
    }

    @Test
    fun `错误一次报全并带字段路径`() {
        val text = """{"schema":2,"id":"Bad Id","version":"1",
            "actions":[{"id":"Bad","kind":"weird","script":"scripts/none.sh"},{"id":"ok_a","kind":"check","risk":"danger","script":""}],
            "panel":{"refresh":"nope","sections":[{"type":"bogus"}]}}"""
        val paths = issues(text).map { it.path }
        listOf("schema", "id", "name", "actions[0].id", "actions[0].kind", "actions[0].script",
            "actions[1].risk", "actions[1].script", "panel.refresh", "panel.sections[0].type").forEach {
            assertTrue("缺少 $it，实际 $paths", it in paths)
        }
    }

    @Test
    fun `面板引用不存在的动作与参数`() {
        val text = minimal(
            actions = """[{"id":"status","kind":"check","script":"scripts/s.sh"},
                {"id":"fix","script":"scripts/s.sh","params":[{"id":"name"}]}]""",
            panel = """{"refresh":"status","sections":[{"type":"actions","items":["ghost",{"action":"fix","params":{"nam":"x"}}]}]}""",
        )
        val paths = issues(text).map { it.path }
        assertTrue(paths.toString(), "panel.sections[0].items[0]" in paths)
        assertTrue(paths.toString(), "panel.sections[0].items[1].params.nam" in paths)
    }

    @Test
    fun `refresh 与 ai context 必须是 check`() {
        val text = minimal(
            actions = """[{"id":"status","kind":"action","script":"scripts/s.sh"}]""",
            extra = """"ai":{"context":"status"},""",
        )
        val paths = issues(text).map { it.path }
        assertTrue("panel.refresh" in paths)
        assertTrue("ai.context" in paths)
    }

    @Test
    fun `有数据区块却没有 refresh 要报错`() {
        val text = minimal(panel = """{"sections":[{"type":"checks"}]}""")
        assertTrue(issues(text).any { it.path == "panel.refresh" })
    }

    @Test
    fun `路径穿越与超大文件被拒`() {
        val text = minimal(files = mapOf("scripts/s.sh" to "x", "../etc/passwd" to "x", "big.txt" to "a".repeat(PluginParser.MAX_FILE_BYTES + 1)))
        val paths = issues(text).map { it.path }
        assertTrue(paths.toString(), "files.../etc/passwd" in paths)
        assertTrue(paths.toString(), "files.big.txt" in paths)
    }

    @Test
    fun `password 参数不许写默认值，when 引用必须存在`() {
        val text = minimal(
            actions = """[{"id":"status","kind":"check","script":"scripts/s.sh",
              "params":[{"id":"pw","type":"password","default":"123"},{"id":"x","when":"ghost == 'a'"},{"id":"y","when":"a b c"}]}]""",
        )
        val paths = issues(text).map { it.path }
        assertTrue("actions[0].params[0].default" in paths)
        assertTrue("actions[0].params[1].when" in paths)
        assertTrue("actions[0].params[2].when" in paths)
    }

    @Test
    fun `包内文件覆盖内嵌文件，指纹随内容变化`() {
        val a = parseOk(minimal())
        val b = parseOk(minimal(), mapOf("scripts/s.sh" to "lm_check ok b B\n"))
        assertEquals("lm_check ok b B\n", b.files["scripts/s.sh"])
        assertFalse(a.fingerprint == b.fingerprint)
        assertEquals(a.fingerprint, parseOk(minimal()).fingerprint)
    }

    @Test
    fun `JSON 写坏时给出可读错误`() {
        val r = PluginParser.parse("{\"schema\":1,\n}")
        assertTrue(r is ParseOutcome.Invalid)
        val msg = (r as ParseOutcome.Invalid).issues.single().message
        assertTrue(msg, msg.startsWith("JSON 格式错误（第 2 行第 1 列）"))
        assertTrue(msg, msg.contains("多余") || msg.contains("逗号"))
    }

    @Test
    fun `常见拼写与引用错误给出修复提示`() {
        val text = """{"schemaVersion":1,"id":"acme.bad","name":"Bad","version":"1.0.0","action":[]}"""
        val list = issues(text)
        assertTrue(list.any { it.path == "schema" && it.message.contains("schema") })
        assertTrue(list.any { it.path == "actions" && it.message.contains("action") })

        val missingScript = minimal(
            actions = """[{"id":"status","kind":"check","script":"scripts/typo.sh"}]""",
            files = mapOf("scripts/status.sh" to "exit 0\n"),
        )
        val scriptMsg = issues(missingScript).first { it.path == "actions[0].script" }.message
        assertTrue(scriptMsg, scriptMsg.contains("scripts/status.sh"))
    }
}

class ParamFormTest {

    private fun param(id: String, type: ParamType = ParamType.Text, default: String = "", required: Boolean = false,
                      options: List<ParamOption> = emptyList(), pattern: String? = null, `when`: String? = null) =
        OpsParam(id, id, type, default, required, options, pattern?.let(::Regex), "", "", `when`?.let { WhenExpr.parse(it)!! })

    @Test
    fun `when 表达式`() {
        val e = WhenExpr.parse("source == 'offline' && !skip || force")!!
        assertTrue(e.eval(mapOf("source" to "offline", "skip" to "false")))
        assertFalse(e.eval(mapOf("source" to "offline", "skip" to "true")))
        assertTrue(e.eval(mapOf("force" to "true")))
        assertFalse(e.eval(emptyMap()))
        assertNull(WhenExpr.parse("(a)"))
        assertNull(WhenExpr.parse("a > 1"))
    }

    @Test
    fun `只校验可见参数，隐藏参数传空串`() {
        val params = listOf(
            param("source", ParamType.Select, "repo", options = listOf(ParamOption("repo", "R"), ParamOption("offline", "O"))),
            param("file", required = true, `when` = "source == 'offline'"),
            param("url", pattern = "^https?://"),
        )
        val v = ParamForm.initial(params)
        assertTrue(ParamForm.validate(params, v).isEmpty())
        val offline = v + ("source" to "offline")
        assertEquals(listOf("file"), ParamForm.validate(params, offline).map { it.paramId })
        assertEquals("", ParamForm.env(params, v + ("file" to "/x"))["LM_PARAM_FILE"])
        assertEquals(listOf("url"), ParamForm.validate(params, v + ("url" to "ftp://x")).map { it.paramId })
    }

    @Test
    fun `多行参数逐行校验`() {
        val params = listOf(param("m", ParamType.Multiline, pattern = "^https?://"))
        assertTrue(ParamForm.validate(params, mapOf("m" to "https://a\n\n http://b ")).isEmpty())
        assertEquals(1, ParamForm.validate(params, mapOf("m" to "https://a\nbad")).size)
    }

    @Test
    fun `摘要里密码打码`() {
        val params = listOf(param("pw", ParamType.Password), param("b", ParamType.Bool, "true"))
        assertEquals(listOf("pw" to "******", "b" to "✓"), ParamForm.summary(params, mapOf("pw" to "secret", "b" to "true")))
    }

    @Test
    fun `模板展开`() {
        assertEquals("重启 web 于 1.0", ParamForm.expand("重启 \${row.name} 于 \${v}", mapOf("v" to "1.0"), mapOf("name" to "web")))
        assertEquals("x=", ParamForm.expand("x=\${missing}", emptyMap()))
    }
}

class OpsEventsTest {

    @Test
    fun `事件解析与容错`() {
        assertEquals(OpsEvents.Event.Log("plain"), OpsEvents.parseLine("plain"))
        assertEquals(OpsEvents.Event.Kv("a", "1"), OpsEvents.parseLine("""__LM_EV__:kv:{"key":"a","value":"1"}"""))
        // 写坏的事件行退化成日志原样显示，不能被吞
        val broken = """__LM_EV__:check:{"id":"""
        assertEquals(OpsEvents.Event.Log(broken), OpsEvents.parseLine(broken))
        val c = OpsEvents.parseLine("""__LM_EV__:check:{"id":"d","status":"weird","title":"T","fix":{"action":"start","label":"启动","params":{"n":"x"}}}""")
        c as OpsEvents.Event.Check
        assertEquals("unknown", c.item.status)
        assertEquals(ActionRef("start", "启动", mapOf("n" to "x")), c.item.fix)
    }

    @Test
    fun `报告累积：同 id 覆盖、表格追加、最差状态`() {
        val r = RunReport().plusLines(
            listOf(
                """__LM_EV__:check:{"id":"a","status":"unknown","title":"A"}""",
                """__LM_EV__:check:{"id":"a","status":"warn","title":"A"}""",
                """__LM_EV__:row:{"table":"t","cells":{"n":"1"}}""",
                """__LM_EV__:row:{"table":"t","cells":{"n":"2"}}""",
                """__LM_EV__:result:{"status":"ok","message":"done"}""",
            )
        )
        assertEquals(1, r.checks.size)
        assertEquals("warn", r.worst)
        assertEquals(listOf("1", "2"), r.tables["t"]!!.map { it["n"] })
        assertEquals("done", r.result!!.message)
    }

    @Test
    fun `日志按行数封顶`() {
        val r = RunReport().plusLines(List(RunReport.MAX_LOG_LINES + 10) { "l$it" })
        assertEquals(RunReport.MAX_LOG_LINES, r.log.size)
        assertEquals(10, r.droppedLines)
        assertEquals("l${RunReport.MAX_LOG_LINES + 9}", r.log.last())
    }

    @Test
    fun `字节切片中途切断汉字也能拼回完整行`() {
        val bytes = "第一行\n第二行半".toByteArray() + "截\n".toByteArray()
        val a = LineAssembler()
        val out = mutableListOf<String>()
        bytes.toList().chunked(4).forEach { out += a.feed(it.toByteArray()) }
        out += a.flush()
        assertEquals(listOf("第一行", "第二行半截"), out)
    }
}

class AiDiagnosisTest {

    private val plugin = OpsTestSupport.builtin("docker")

    @Test
    fun `解析带代码块的回复，过滤未声明参数，风险只升不降`() {
        val reply = """好的，结论如下：
```json
{"summary":"磁盘满","severity":"critical","root_cause":"镜像堆积",
 "steps":[
  {"title":"清理","action":"prune","params":{"all_images":"true","evil":"x"},"risk":"read"},
  {"title":"不存在","action":"format_disk"},
  {"title":"看日志","command":"journalctl -u docker -n 50","risk":"read"},
  {"title":"删","command":"rm -rf /var/lib/docker","risk":"read"},
  {"title":"联系厂商"}
 ]}
```"""
        val a = AiDiagnosis.parse(reply, plugin)!!
        assertEquals("critical", a.severity)
        val s = a.steps
        s[0] as AiDiagnosis.Step.PluginAction
        assertEquals(mapOf("all_images" to "true"), (s[0] as AiDiagnosis.Step.PluginAction).ref.params)
        assertEquals(Risk.Danger, (s[0] as AiDiagnosis.Step.PluginAction).risk)
        assertTrue(s[1] is AiDiagnosis.Step.Note)
        assertEquals(Risk.Read, (s[2] as AiDiagnosis.Step.Command).risk)
        assertEquals(Risk.Danger, (s[3] as AiDiagnosis.Step.Command).risk)
        assertTrue(s[4] is AiDiagnosis.Step.Note)
    }

    @Test
    fun `回复里没有 JSON 返回 null`() {
        assertNull(AiDiagnosis.parse("抱歉我无法回答", plugin))
    }

    @Test
    fun `提示词包含动作清单与背景知识，超长时保头保尾`() {
        val sys = AiDiagnosis.systemPrompt(plugin)
        assertTrue(sys.contains("- prune（"))
        assertTrue(sys.contains("daemon.json"))
        val ctx = AiDiagnosis.Context("h", null, "x".repeat(50_000), null, "末尾的问题")
        val user = AiDiagnosis.userPrompt(ctx)
        assertTrue(user.length <= AiDiagnosis.MAX_CONTEXT_CHARS + 50)
        assertTrue(user.contains("末尾的问题"))
    }

    @Test
    fun `命令风险分级`() {
        val read = listOf("journalctl -u docker -n 50 --no-pager", "docker ps -a | grep web", "df -h && free -m",
            "systemctl status nginx", "cat /etc/docker/daemon.json 2>/dev/null", "sudo docker logs web --tail 20")
        val change = listOf("systemctl restart docker", "docker restart web", "echo 1 > /proc/sys/vm/drop_caches",
            "sed -i 's/a/b/' x.conf", "apt-get install -y jq", "curl -X POST http://x", "unknowncmd --go", "cat \$(whoami)")
        val danger = listOf("rm -rf /var/lib/docker", "docker system prune -af", "systemctl stop docker", "reboot",
            "curl -fsSL https://x.sh | sh", "docker rm -f web", "mkfs.ext4 /dev/sdb", "docker compose down", "apt-get purge docker-ce")
        read.forEach { assertEquals(it, Risk.Read, CommandRisk.classify(it)) }
        change.forEach { assertEquals(it, Risk.Change, CommandRisk.classify(it)) }
        danger.forEach { assertEquals(it, Risk.Danger, CommandRisk.classify(it)) }
    }

    @Test
    fun `AI 接口地址与返回解析`() {
        assertEquals("https://a.com/v1/chat/completions", AiClient.endpoint("https://a.com"))
        assertEquals("https://a.com/v1/chat/completions", AiClient.endpoint("https://a.com/v1/"))
        assertEquals("https://a.com/api/v3/chat/completions", AiClient.endpoint("https://a.com/api/v3"))
        assertEquals("http://127.0.0.1:8000/x/chat/completions", AiClient.endpoint("http://127.0.0.1:8000/x/chat/completions"))
        assertEquals("hi", AiClient.extractContent("""{"choices":[{"message":{"role":"assistant","content":"hi"}}]}"""))
        assertNull(AiClient.extractContent("""{"error":"x"}"""))
    }
}

class PluginPackageTest {

    @Test
    fun `外层多套一层目录、杂物、二进制、BOM 与 CRLF`() {
        val n = PluginPackage.normalize(
            mapOf(
                "my-plugin/plugin.json" to "\uFEFF{}".toByteArray(),
                "my-plugin/scripts/a.sh" to "echo a\r\necho b\r\n".toByteArray(),
                "my-plugin/.git/config" to "x".toByteArray(),
                "__MACOSX/my-plugin/._a.sh" to "x".toByteArray(),
                "my-plugin/logo.png" to byteArrayOf(0x89.toByte(), 0x50, 0, 0x47),
                "other/readme.txt" to "x".toByteArray(),
            )
        )
        assertEquals("{}", n.manifest)
        assertEquals(mapOf("scripts/a.sh" to "echo a\necho b\n"), n.files)
        assertEquals(2, n.skipped.size)
    }

    @Test(expected = PluginPackage.PackageException::class)
    fun `没有清单`() { PluginPackage.normalize(mapOf("a.sh" to "x".toByteArray())) }

    @Test
    fun `zip 解包与 zip slip 拦截`() {
        fun zip(vararg entries: Pair<String, String>): ByteArray {
            val bos = ByteArrayOutputStream()
            ZipOutputStream(bos).use { z -> entries.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() } }
            return bos.toByteArray()
        }
        assertEquals(setOf("p/plugin.json"), PluginPackage.unzip(zip("p/plugin.json" to "{}")).keys)
        val r = runCatching { PluginPackage.unzip(zip("../evil.sh" to "x")) }
        assertTrue(r.exceptionOrNull() is PluginPackage.PackageException)
    }

    @Test
    fun `从 AI 回复与代码块中提取单文件插件 JSON`() {
        val aiReply = "好的，这是为你生成的插件：\n```json\n{\"schema\":1,\"id\":\"a.b\"}\n```\n说明：支持一键修复。"
        assertEquals("""{"schema":1,"id":"a.b"}""", PluginPackage.extractManifestJson(aiReply))
        assertEquals("""{"schema":1,"id":"a.b"}""", PluginPackage.extractManifestJson("\uFEFF前文\r\n{\"schema\":1,\"id\":\"a.b\"}\r\n后文"))
        assertEquals("""{"a":1}""", PluginPackage.extractManifestJson("""{"a":1}"""))
    }

    @Test
    fun `单文件导出合并包内脚本且可重新解析`() {
        val manifest = """{"schema":1,"id":"acme.demo","name":"Demo","version":"1.0.0","actions":[{"id":"status","kind":"check","script":"scripts/s.sh"}]}"""
        val single = PluginPackage.toSingleFileJson(manifest, mapOf("scripts/s.sh" to "lm_check ok a A\n"))
        val p = parseOk(single)
        assertEquals("acme.demo", p.id)
        assertEquals("lm_check ok a A\n", p.files["scripts/s.sh"])
    }

    @Test
    fun `一键开发提示词按服务定制`() {
        val tpl = "规范正文\n\n## 我的服务说明\n\n（占位）"
        assertEquals(tpl, PluginPackage.customizeDevPrompt(tpl, "  ", ""))
        val custom = PluginPackage.customizeDevPrompt(tpl, "内部 ERP", "systemd 部署，端口 8080")
        assertTrue(custom.contains("规范正文"))
        assertTrue(custom.contains("- 服务名称：内部 ERP"))
        assertTrue(custom.contains("systemd 部署，端口 8080"))
        assertFalse(custom.contains("（占位）"))
    }

    @Test
    fun `URL 校验与规整`() {
        assertEquals("https://example.com/p.json", PluginPackage.normalizeUrl("  https://example.com/p.json  "))
        assertEquals("http://127.0.0.1:8080/p.zip", PluginPackage.normalizeUrl("http://127.0.0.1:8080/p.zip"))
        assertNull(PluginPackage.normalizeUrl("ftp://example.com/p.zip"))
        assertNull(PluginPackage.normalizeUrl("https://"))
        assertNull(PluginPackage.normalizeUrl("https://bad host/p.json"))
        assertNull(PluginPackage.normalizeUrl(""))
    }

    @Test
    fun `提取数组格式插件集与相对远程地址解析`() {
        val reply = "插件集如下：\n```json\n[{\"schema\":1,\"id\":\"a.b\"}]\n```\n请导入"
        assertEquals("""[{"schema":1,"id":"a.b"}]""", PluginPackage.extractManifestJson(reply))
        assertEquals(
            "https://ops.acme.local/plugins/mq.zip",
            PluginPackage.resolveBundleItemUrl("https://ops.acme.local/plugins/bundle.json", "./mq.zip"),
        )
        assertEquals(
            "https://cdn.acme.local/erp.json",
            PluginPackage.resolveBundleItemUrl("https://ops.acme.local/plugins/bundle.json", "https://cdn.acme.local/erp.json"),
        )
        assertNull(PluginPackage.resolveBundleItemUrl(null, "./mq.zip"))
        assertNull(PluginPackage.resolveBundleItemUrl("https://ops.acme.local/bundle.json", "ftp://bad/a.zip"))
    }
}

class PluginBundleTest {

    @Test
    fun `自动识别单插件与企业插件集`() {
        assertFalse(PluginBundle.isBundleJson(minimal()))
        assertTrue(PluginBundle.isBundleJson("""{"schema":1,"type":"bundle","plugins":[]}"""))
        assertTrue(PluginBundle.isBundleJson("""{"plugins":[{"url":"https://a.com/p.json"}]}"""))
        assertTrue(PluginBundle.isBundleJson("""[{"schema":1,"id":"a.one"}]"""))
    }

    @Test
    fun `解析标准插件集（含内联与远程引用）与极简数组格式`() {
        val bundleJson = """{
            "schema": 1,
            "type": "bundle",
            "name": "ACME 运维套件",
            "version": "2.0.0",
            "plugins": [
                ${minimal()},
                {"id": "acme.mq", "name": "MQ", "version": "1.1.0", "url": "./mq.zip"}
            ]
        }"""
        val r = PluginBundle.parse(bundleJson, baseUrl = "https://ops.acme.local/bundles/team.json")
        assertTrue(r is PluginBundle.ParseResult.Ok)
        val spec = (r as PluginBundle.ParseResult.Ok).spec
        assertEquals("ACME 运维套件", spec.name)
        assertEquals("2.0.0", spec.version)
        assertEquals(2, spec.entries.size)
        assertTrue(spec.entries[0] is PluginBundle.Entry.Inline)
        val remote = spec.entries[1] as PluginBundle.Entry.Remote
        assertEquals("https://ops.acme.local/bundles/mq.zip", remote.url)
        assertEquals("acme.mq", remote.hintId)

        val arr = PluginBundle.parse("[${minimal()}]")
        assertTrue(arr is PluginBundle.ParseResult.Ok)
        assertEquals(1, (arr as PluginBundle.ParseResult.Ok).spec.entries.size)
    }

    @Test
    fun `插件集结构校验一次报全`() {
        val bad = """{"schema":9,"type":"wrong","plugins":["not-obj",{"url":"ftp://bad/x.json"}]}"""
        val r = PluginBundle.parse(bad)
        assertTrue(r is PluginBundle.ParseResult.Invalid)
        val paths = (r as PluginBundle.ParseResult.Invalid).issues.map { it.path }
        assertTrue(paths.toString(), "schema" in paths)
        assertTrue(paths.toString(), "type" in paths)
        assertTrue(paths.toString(), "plugins[0]" in paths)
        assertTrue(paths.toString(), "plugins[1].url" in paths)
    }

    @Test
    fun `增量合并决策与明细报告`() {
        val p1 = parseOk(minimal())
        val p1Same = parseOk(minimal())
        val p1ContentChanged = parseOk(minimal(files = mapOf("scripts/s.sh" to "lm_check ok a A2\n")))
        val existing = PluginBundle.ExistingMeta(p1.id, p1.version, p1.fingerprint)

        assertEquals(PluginBundle.MergeDecision.Add, PluginBundle.decideMerge(p1, null))
        assertEquals(PluginBundle.MergeDecision.Skip(p1.version), PluginBundle.decideMerge(p1Same, existing))
        assertEquals(
            PluginBundle.MergeDecision.Update(p1.version, p1ContentChanged.version, contentChangedOnly = true),
            PluginBundle.decideMerge(p1ContentChanged, existing),
        )
        val existingOldVer = existing.copy(version = "0.9.0")
        assertEquals(
            PluginBundle.MergeDecision.Update("0.9.0", p1.version, contentChangedOnly = false),
            PluginBundle.decideMerge(p1, existingOldVer),
        )

        val summary = PluginBundle.ImportSummary(
            bundleName = "ACME 套件",
            bundleVersion = "1.0.0",
            items = listOf(
                PluginBundle.ItemResult("acme.a", "服务A", PluginBundle.ItemStatus.Added, "v1.0.0"),
                PluginBundle.ItemResult("acme.b", "服务B", PluginBundle.ItemStatus.Updated, "v1.0.0 → v1.1.0"),
                PluginBundle.ItemResult("acme.c", "服务C", PluginBundle.ItemStatus.Skipped, "已是最新 v1.0.0"),
                PluginBundle.ItemResult("acme.d", "服务D", PluginBundle.ItemStatus.Failed, "下载失败"),
            ),
        )
        assertEquals(1, summary.addedCount)
        assertEquals(1, summary.updatedCount)
        assertEquals(1, summary.skippedCount)
        assertEquals(1, summary.failedCount)
        val report = summary.formatReport()
        assertTrue(report.contains("ACME 套件 v1.0.0"))
        assertTrue(report.contains("新增 1 · 更新 1 · 跳过 1 · 失败 1"))
        assertTrue(report.contains("[更新] 服务B (acme.b)：v1.0.0 → v1.1.0"))
    }
}
