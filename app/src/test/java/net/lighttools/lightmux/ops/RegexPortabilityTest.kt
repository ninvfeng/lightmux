package net.lighttools.lightmux.ops

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Android 的正则引擎是 ICU，比桌面 JVM 严格：字面量 `{` / `}` 必须转义，JVM 却放行。
 * 于是「单测全绿、真机一进面板就崩」——ParamForm 的模板正则在真机上就是这么崩的。
 * JVM 单测跑不了 ICU，只能扫源码：正则字面量里不属于 `{n}` / `{n,m}` 量词的花括号都必须带反斜杠。
 */
class RegexPortabilityTest {

    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    @Test
    fun `正则字面量里的花括号都已转义或属于量词`() {
        val literal = Regex("""Regex\(\s*(""${'"'}(.*?)""${'"'}|"((?:[^"\\]|\\.)*)")""")
        val quantifier = Regex("""\{\d+(,\d*)?\}""")
        val bad = mutableListOf<String>()
        main.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            literal.findAll(f.readText()).forEach { m ->
                val raw = m.groupValues[2].ifEmpty { m.groupValues[3] }
                val stripped = quantifier.replace(raw, "")
                // 去掉已转义的（raw 串里是 \{，普通串里是 \\{）
                val unescaped = Regex("""(?<!\\)[{}]""").containsMatchIn(stripped)
                if (unescaped) bad += "${f.name}: $raw"
            }
        }
        assertEquals("以下正则在 Android 上会抛 PatternSyntaxException", emptyList<String>(), bad)
    }
}
