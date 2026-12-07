package net.lighttools.lightmux.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectionTest {

    private fun plugin(id: String, name: String = id, extraActions: String = "", stats: String = ""): OpsPlugin =
        OpsTestSupport.parseOk(
            """{"schema":1,"id":"$id","name":"$name","version":"1.0.0","icon":"🧪",
              "panel":{"refresh":"status","sections":[
                {"type":"stats","title":"概况","items":[{"label":"版本","value":"${'$'}{version}"},{"label":"内存","value":"${'$'}{mem}"}$stats]},
                {"type":"checks"}]},
              "ai":{"context":"collect","hint":"$name 背景知识"},
              "actions":[
                {"id":"status","kind":"check","script":"s.sh","hidden":true},
                {"id":"collect","kind":"check","script":"s.sh","hidden":true},
                {"id":"restart","label":"重启","kind":"action","risk":"change","script":"s.sh"},
                {"id":"logs","label":"日志","kind":"check","script":"s.sh","params":[{"id":"lines","type":"number","default":100}]}
                $extraActions
              ],
              "files":{"s.sh":"lm_check ok a A\n"}}"""
        )

    private fun report(vararg lines: String) = RunReport().plusLines(lines.toList())

    private fun check(status: String, id: String, title: String, detail: String = "", fix: String = "") =
        """__LM_EV__:check:{"id":"$id","status":"$status","title":"$title","detail":"$detail"$fix}"""

    private fun kv(k: String, v: String) = """__LM_EV__:kv:{"key":"$k","value":"$v"}"""

    @Test
    fun `结论判定：未部署优先、执行失败不伪装成未知、按最差检查项`() {
        val absent = report(kv(Inspection.ABSENT_KEY, "未检测到 Redis"), check("fail", "installed", "未安装"))
        assertEquals(Inspection.Outcome.Absent, Inspection.outcomeOf(absent, 0, null))
        assertEquals(Inspection.Outcome.RunError, Inspection.outcomeOf(null, null, "需要 sudo 密码"))
        // 脚本崩了且没吐检查项 → 执行失败；有检查项则按检查项算
        assertEquals(Inspection.Outcome.RunError, Inspection.outcomeOf(report("boom"), 2, null))
        assertEquals(Inspection.Outcome.Warn, Inspection.outcomeOf(report(check("warn", "a", "A")), 2, null))
        assertEquals(Inspection.Outcome.Fail, Inspection.outcomeOf(report(check("ok", "a", "A"), check("fail", "b", "B")), 0, null))
        assertEquals(Inspection.Outcome.Ok, Inspection.outcomeOf(report(check("ok", "a", "A"), check("info", "b", "B")), 0, null))
        assertEquals(Inspection.Outcome.Unknown, Inspection.outcomeOf(report("没有检查项"), 0, null))

        val r = Inspection.result(plugin("pp"), report("line1", "最后一行错误"), 3, null, 10)
        assertEquals(Inspection.Outcome.RunError, r.outcome)
        assertTrue(r.error!!.contains("退出码 3") && r.error!!.contains("最后一行错误"))
    }

    @Test
    fun `汇总：整体结论与检查项计数，未部署的检查项不计入`() {
        val ok = Inspection.result(plugin("aa"), report(check("ok", "x", "X"), check("info", "y", "Y")), 0, null, 1)
        val warn = Inspection.result(plugin("bb"), report(check("warn", "x", "X"), check("ok", "y", "Y")), 0, null, 1)
        val absent = Inspection.result(plugin("cc"), report(kv(Inspection.ABSENT_KEY, "无"), check("fail", "i", "未安装")), 0, null, 1)
        val err = Inspection.result(plugin("dd"), null, null, "连接失败", 1)

        val s = Inspection.summarize(listOf(ok, warn, absent, err))
        assertEquals(4, s.total)
        assertEquals(1, s.count(Inspection.Outcome.Ok))
        assertEquals(1, s.count(Inspection.Outcome.Absent))
        assertEquals(1, s.count(Inspection.Outcome.RunError))
        assertEquals(Inspection.Outcome.Warn, s.overall)
        assertNull("未部署插件的 fail 不能算进检查项", s.checks["fail"])
        assertEquals(2, s.checks["ok"])

        val fail = Inspection.result(plugin("ee"), report(check("fail", "x", "X")), 0, null, 1)
        assertEquals(Inspection.Outcome.Fail, Inspection.summarize(listOf(ok, fail)).overall)
        assertEquals(Inspection.Outcome.Ok, Inspection.summarize(listOf(ok, absent)).overall)
        // 全部未部署：没有任何结论可下，不能显示成「正常」
        assertEquals(Inspection.Outcome.Unknown, Inspection.summarize(listOf(absent)).overall)
        assertEquals(listOf("ee", "aa"), Inspection.sorted(listOf(ok, fail)).map { it.plugin.id })
    }

    @Test
    fun `只有声明了 refresh 的插件参与巡检`() {
        val noRefresh = OpsTestSupport.parseOk(
            """{"schema":1,"id":"t.norefresh","name":"N","version":"1","actions":[{"id":"a","kind":"action","risk":"change","script":"s.sh"}],"files":{"s.sh":"true"}}"""
        )
        assertEquals(listOf("aa"), Inspection.eligible(listOf(plugin("aa"), noRefresh)).map { it.id })
    }

    @Test
    fun `关键指标取自面板 stats 并跳过空值`() {
        val r = Inspection.result(plugin("aa"), report(kv("version", "8.2.0"), kv("mem", "-")), 0, null, 1)
        assertEquals(listOf("版本" to "8.2.0"), Inspection.metrics(r))
    }

    @Test
    fun `Markdown 报告：总览表、问题优先、未部署与执行失败分组、表格转义`() {
        val mysql = Inspection.result(
            plugin("mysql", "MySQL"),
            report(
                kv("version", "8.2.0"), kv("mem", "1G|2G"),
                check("ok", "running", "MySQL 运行中"),
                check("warn", "conn", "连接数偏高", "峰值 140", ""","fix":{"action":"processlist","label":"查看会话","params":{}}"""),
            ),
            0, null, 1,
        )
        val redis = Inspection.result(plugin("redis", "Redis"), report(kv(Inspection.ABSENT_KEY, "未检测到 Redis")), 0, null, 1)
        val nginx = Inspection.result(plugin("nginx", "Nginx"), null, null, "需要 sudo 密码", 1)
        val sys = Inspection.result(plugin("sys", "系统"), report(check("fail", "disk", "磁盘 95%", "/data")), 0, null, 1)

        val md = Inspection.markdown("web-01（root@10.0.0.1:22）", "2026-12-07 10:00:00", listOf(mysql, redis, nginx, sys))
        assertTrue(md.startsWith("# 综合巡检报告"))
        assertTrue(md.contains("- **主机**：web-01"))
        assertTrue(md.contains("- **结论**：❌ 异常"))
        assertTrue(md.contains("| 服务 | 结论 | 异常 | 警告 | 关键指标 |"))
        // 表格单元格里的竖线要转义，否则整张表错位
        assertTrue(md.contains("内存 1G\\|2G"))
        // 总览按严重程度排：异常的系统在 MySQL 之前
        assertTrue(md.indexOf("| 🧪 系统 |") < md.indexOf("| 🧪 MySQL |"))
        val problems = md.substringAfter("## 需要处理的问题").substringBefore("## 执行失败")
        assertTrue(problems.contains("❌ **磁盘 95%** —— /data"))
        assertTrue(problems.contains("⚠️ **连接数偏高** —— 峰值 140（建议操作：查看会话）"))
        assertFalse("正常项不进问题清单", problems.contains("MySQL 运行中"))
        assertTrue(md.contains("## 执行失败\n\n- Nginx：需要 sudo 密码"))
        assertTrue(md.contains("## 未部署\n\n- Redis：未检测到 Redis"))
        assertTrue(md.contains("✅ MySQL 运行中"))
        assertTrue(md.endsWith("\n"))

        val clean = Inspection.markdown("h", "t", listOf(Inspection.result(plugin("aa"), report(check("ok", "x", "X")), 0, null, 1)))
        assertTrue(clean.contains("无。所有已部署服务的检查项均正常。"))
    }

    @Test
    fun `跨服务 AI：提示词带各插件动作与背景，解析按插件落到声明过的动作`() {
        val mysql = plugin("mysql", "MySQL")
        val redis = plugin("redis", "Redis", extraActions = """,{"id":"purge","label":"清理","kind":"action","risk":"danger","script":"s.sh"}""")
        val results = listOf(
            Inspection.result(mysql, report(check("fail", "disk", "磁盘满")), 0, null, 1),
            Inspection.result(redis, report(check("fail", "rdb", "快照失败")), 0, null, 1),
        )
        val sys = Inspection.systemPrompt(results.map { it.plugin })
        assertTrue(sys.contains("[mysql] MySQL") && sys.contains("[redis] Redis"))
        assertTrue(sys.contains("- restart（重启，action，risk=change）"))
        assertTrue(sys.contains("logs（日志，check，risk=read） 参数：lines"))
        assertFalse("refresh / collect 不该作为处理步骤给 AI", sys.contains("- status（"))
        assertTrue(sys.contains("[redis] Redis 背景知识"))
        val user = Inspection.userPrompt("h", results, null)
        assertTrue(user.contains("## [mysql] MySQL —— 异常") && user.contains("- [fail] 磁盘满"))

        val reply = """好的：
```json
{"summary":"磁盘写满","severity":"critical","root_cause":"/data 满导致两者同时失败",
 "steps":[
  {"title":"看日志","reason":"确认","plugin":"mysql","action":"logs","params":{"lines":"500","evil":"x"},"risk":"read"},
  {"title":"清理","plugin":"Redis","action":"purge","risk":"read"},
  {"title":"未巡检插件","plugin":"nginx","action":"restart","risk":"change"},
  {"title":"删日志","command":"rm -rf /data/logs/old","risk":"read"},
  {"title":"联系 DBA","reason":"人工"}
 ]}
```"""
        val advice = Inspection.parseAdvice(reply, results.map { it.plugin })
        assertNotNull(advice)
        advice!!
        assertEquals("critical", advice.severity)
        assertEquals(5, advice.steps.size)
        val s0 = advice.steps[0]
        assertEquals("mysql", s0.pluginId)
        val a0 = s0.step as AiDiagnosis.Step.PluginAction
        assertEquals(mapOf("lines" to "500"), a0.ref.params)
        // 按插件名也能匹配；风险取动作声明与 AI 自报的较高者
        val s1 = advice.steps[1]
        assertEquals("redis", s1.pluginId)
        assertEquals(Risk.Danger, (s1.step as AiDiagnosis.Step.PluginAction).risk)
        // 没参与巡检的插件 → 只能人工处理
        assertNull(advice.steps[2].pluginId)
        assertTrue(advice.steps[2].step is AiDiagnosis.Step.Note)
        assertEquals(Risk.Danger, (advice.steps[3].step as AiDiagnosis.Step.Command).risk)
        assertTrue(advice.steps[4].step is AiDiagnosis.Step.Note)

        assertNull(Inspection.parseAdvice("抱歉，我无法分析", results.map { it.plugin }))
    }

    @Test
    fun `超长上下文保头保尾`() {
        val many = (1..400).joinToString(",") { """{"id":"c$it","status":"warn","title":"检查项 $it 的标题比较长需要占用篇幅","detail":"详情详情详情详情详情详情"}""" }
        val r = Inspection.result(plugin("aa"), report(*many.split("},").map { "__LM_EV__:check:" + it.removeSuffix("}") + "}" }.toTypedArray()), 0, null, 1)
        val user = Inspection.userPrompt("h", listOf(r), "问题")
        assertTrue(user.length <= Inspection.MAX_CONTEXT_CHARS)
        assertTrue(user.contains("中间省略"))
        assertTrue("需求在尾部，必须保留", user.trimEnd().endsWith("问题"))
    }
}
