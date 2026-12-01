package net.lighttools.lightmux.ops

/**
 * 插件子系统专用的极简 JSON 读写。
 *
 * 不用 `org.json` 的理由和 [net.lighttools.lightmux.data.StoreCodec] 一样：它在 JVM 单测里是只会抛
 * `Stub!` 的桩，而清单解析、事件协议、AI 回复解析恰恰是这套子系统里最该被单测兜住的部分。
 * 为此再拉一个序列化库进 APK 不值——这里两百行就够，产物只有 Kotlin 原生类型：
 * `Map<String, Any?>` / `List<Any?>` / `String` / `Long` / `Double` / `Boolean` / `null`。
 */
object Json {

    class ParseException(message: String, val offset: Int) : Exception("$message (at $offset)")

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val value = p.value()
        p.skipWs()
        if (!p.atEnd()) throw ParseException("unexpected trailing content", p.pos)
        return value
    }

    fun parseObject(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw ParseException("top level is not an object", 0)

    fun stringify(value: Any?): String = StringBuilder().also { write(it, value) }.toString()

    fun quote(s: String): String = StringBuilder().also { writeString(it, s) }.toString()

    private fun write(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> writeString(sb, value)
            is Boolean -> sb.append(value)
            is Int, is Long -> sb.append(value)
            is Number -> {
                val d = value.toDouble()
                // JSON 没有 NaN / Infinity，写出去对端直接解析失败；落成 null 至少整份文档还能用
                if (d.isNaN() || d.isInfinite()) sb.append("null")
                else if (d == Math.floor(d) && kotlin.math.abs(d) < 1e15) sb.append(d.toLong())
                else sb.append(d)
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    write(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (v in value) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, v)
                }
                sb.append(']')
            }
            else -> writeString(sb, value.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }

    private class Parser(val s: String) {
        var pos = 0
        /** 防的是恶意或写坏的插件包用几万层括号把解析栈打爆——`StackOverflowError` 协程里接不住。 */
        var depth = 0

        fun atEnd() = pos >= s.length

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun value(): Any? {
            if (atEnd()) throw ParseException("unexpected end", pos)
            return when (val c = s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw ParseException("unexpected '$c'", pos)
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, pos)) throw ParseException("expected $word", pos)
            pos += word.length
            return v
        }

        private fun enter() {
            if (++depth > MAX_DEPTH) throw ParseException("nesting too deep", pos)
        }

        private fun obj(): Map<String, Any?> {
            enter()
            pos++
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek() == '}') { pos++; depth--; return map }
            while (true) {
                skipWs()
                if (peek() != '"') throw ParseException("expected key", pos)
                val key = str()
                skipWs()
                if (peek() != ':') throw ParseException("expected ':'", pos)
                pos++
                skipWs()
                map[key] = value()
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> { pos++; depth--; return map }
                    else -> throw ParseException("expected ',' or '}'", pos)
                }
            }
        }

        private fun arr(): List<Any?> {
            enter()
            pos++
            val list = ArrayList<Any?>()
            skipWs()
            if (peek() == ']') { pos++; depth--; return list }
            while (true) {
                skipWs()
                list += value()
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> { pos++; depth--; return list }
                    else -> throw ParseException("expected ',' or ']'", pos)
                }
            }
        }

        private fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'

        private fun str(): String {
            pos++
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw ParseException("unterminated string", pos)
                when (val c = s[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) throw ParseException("bad escape", pos)
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw ParseException("bad unicode escape", pos)
                                val hex = s.substring(pos, pos + 4)
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: throw ParseException("bad unicode escape", pos))
                                pos += 4
                            }
                            else -> throw ParseException("bad escape '\\$e'", pos)
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun num(): Any {
            val start = pos
            if (peek() == '-') pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            val text = s.substring(start, pos)
            return text.toLongOrNull() ?: text.toDoubleOrNull() ?: throw ParseException("bad number '$text'", start)
        }
    }

    private const val MAX_DEPTH = 64
}

/* ---- 宽松取值：清单与 AI 回复都是外部输入，类型错了按「没写」处理，由校验层决定要不要报错 ---- */

internal fun Map<String, Any?>.str(key: String): String? = (this[key] as? String)
internal fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
internal fun Map<String, Any?>.long(key: String): Long? = when (val v = this[key]) {
    is Long -> v
    is Double -> v.toLong()
    is String -> v.toLongOrNull()
    else -> null
}
@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.obj(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>
internal fun Map<String, Any?>.list(key: String): List<Any?>? = this[key] as? List<Any?>
