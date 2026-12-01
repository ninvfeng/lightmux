package net.lighttools.lightmux.ops

import java.io.File

/** 单测共用：定位 assets、造最小插件。 */
object OpsTestSupport {

    /** Gradle 跑单测时工作目录是 app 模块根，IDE 里有时是仓库根，两处都找一下。 */
    val assets: File = listOf(File("src/main/assets"), File("app/src/main/assets"))
        .first { File(it, "ops/lm.sh").exists() }

    val lmLib: String get() = File(assets, "ops/lm.sh").readText()

    fun readDir(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }

    fun builtin(id: String): OpsPlugin {
        val files = readDir(File(assets, "ops/plugins/$id")).toMutableMap()
        val manifest = files.remove(PluginParser.MANIFEST)!!
        return when (val r = PluginParser.parse(manifest, files)) {
            is ParseOutcome.Ok -> r.plugin
            is ParseOutcome.Invalid -> error("builtin $id invalid: ${r.issues}")
        }
    }

    fun minimal(
        actions: String = """[{"id":"status","kind":"check","script":"scripts/s.sh"}]""",
        panel: String = """{"refresh":"status","sections":[{"type":"checks"}]}""",
        files: Map<String, String> = mapOf("scripts/s.sh" to "lm_check ok a A\n"),
        extra: String = "",
    ): String {
        val filesJson = Json.stringify(files)
        return """{"schema":1,"id":"t.demo","name":"Demo","version":"1.0.0",$extra
            "actions":$actions,"panel":$panel,"files":$filesJson}"""
    }

    fun parseOk(text: String, pkg: Map<String, String> = emptyMap()): OpsPlugin =
        when (val r = PluginParser.parse(text, pkg)) {
            is ParseOutcome.Ok -> r.plugin
            is ParseOutcome.Invalid -> error("unexpected issues: ${r.issues}")
        }

    fun issues(text: String): List<PluginIssue> =
        when (val r = PluginParser.parse(text)) {
            is ParseOutcome.Ok -> emptyList()
            is ParseOutcome.Invalid -> r.issues
        }
}
