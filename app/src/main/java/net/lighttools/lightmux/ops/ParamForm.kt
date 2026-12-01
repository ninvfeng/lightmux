package net.lighttools.lightmux.ops

/**
 * 参数的条件显示表达式：`source == 'offline'`、`mode != 'a' && advanced`、`!skip`。
 *
 * 故意只支持这么一小撮：插件作者（以及替他写插件的 AI）只需要「某个选项选了什么就显示什么」，
 * 再往上加括号、比较大小就成了一门要写文档、要排错的语言。不认识的写法在导入时就报错，不会运行时静默失效。
 */
class WhenExpr private constructor(private val anyOf: List<List<Term>>) {

    private data class Term(val key: String, val op: String, val value: String?)

    fun keys(): Set<String> = anyOf.flatten().map { it.key }.toSet()

    fun eval(values: Map<String, String>): Boolean = anyOf.any { all ->
        all.all { t ->
            val v = values[t.key].orEmpty()
            when (t.op) {
                "==" -> v == t.value
                "!=" -> v != t.value
                "truthy" -> truthy(v)
                else -> !truthy(v)
            }
        }
    }

    companion object {
        private val CMP = Regex("""^([a-z][a-z0-9_]*)\s*(==|!=)\s*'([^']*)'$""")
        private val BARE = Regex("""^(!?)\s*([a-z][a-z0-9_]*)$""")

        fun truthy(v: String) = v.isNotEmpty() && v != "false" && v != "0"

        fun parse(text: String): WhenExpr? {
            val groups = text.split("||").map { group ->
                group.split("&&").map { raw ->
                    val t = raw.trim()
                    CMP.matchEntire(t)?.let { m -> Term(m.groupValues[1], m.groupValues[2], m.groupValues[3]) }
                        ?: BARE.matchEntire(t)?.let { m -> Term(m.groupValues[2], if (m.groupValues[1] == "!") "falsy" else "truthy", null) }
                        ?: return null
                }
            }
            return WhenExpr(groups)
        }
    }
}

/** 一处参数错误，[message] 直接给用户看。 */
data class ParamError(val paramId: String, val message: String)

/**
 * 表单求值：初值、可见性、校验、转成环境变量。全部纯逻辑。
 */
object ParamForm {

    /**
     * 初值：先取参数默认值，再用 [preset]（面板按钮或 AI 给的参数）覆盖。
     * preset 里的模板（`${row.name}`）由调用方先展开。
     */
    fun initial(params: List<OpsParam>, preset: Map<String, String> = emptyMap()): Map<String, String> =
        params.associate { p -> p.id to (preset[p.id] ?: p.default) }

    fun visible(params: List<OpsParam>, values: Map<String, String>): List<OpsParam> =
        params.filter { it.visibleWhen?.eval(values) ?: true }

    /** 只校验**可见**的参数：被 when 藏起来的字段不该拦着用户提交。 */
    fun validate(params: List<OpsParam>, values: Map<String, String>): List<ParamError> =
        visible(params, values).mapNotNull { p ->
            val v = values[p.id].orEmpty()
            when {
                p.required && v.isBlank() -> ParamError(p.id, "${p.label} 不能为空")
                v.isEmpty() -> null
                p.type == ParamType.Number && v.toDoubleOrNull() == null -> ParamError(p.id, "${p.label} 必须是数字")
                p.type == ParamType.Select && p.options.none { it.value == v } -> ParamError(p.id, "${p.label} 的取值不在选项里")
                p.type == ParamType.Bool && v != "true" && v != "false" -> ParamError(p.id, "${p.label} 只能是 true / false")
                p.pattern != null && p.type == ParamType.Multiline ->
                    v.lines().filter { it.isNotBlank() }.firstOrNull { !p.pattern.containsMatchIn(it.trim()) }
                        ?.let { ParamError(p.id, "${p.label} 有一行格式不对：$it") }
                p.pattern != null && !p.pattern.containsMatchIn(v) -> ParamError(p.id, "${p.label} 格式不对")
                else -> null
            }
        }

    /**
     * 参数 → `LM_PARAM_<ID>`。被隐藏的参数传空串而不是默认值：脚本里 `[ -n "$LM_PARAM_X" ]`
     * 就能判断「用户这次没走这条分支」，传默认值会让它误以为用户填了。
     */
    fun env(params: List<OpsParam>, values: Map<String, String>): Map<String, String> {
        val shown = visible(params, values).map { it.id }.toSet()
        return params.associate { p ->
            "LM_PARAM_${p.id.uppercase()}" to if (p.id in shown) values[p.id].orEmpty() else ""
        }
    }

    /** 给确认框与审计看的参数摘要，密码打码。 */
    fun summary(params: List<OpsParam>, values: Map<String, String>): List<Pair<String, String>> =
        visible(params, values).map { p ->
            val v = values[p.id].orEmpty()
            p.label to when {
                p.type == ParamType.Password -> if (v.isEmpty()) "" else "******"
                p.type == ParamType.Select -> p.options.firstOrNull { it.value == v }?.label ?: v
                p.type == ParamType.Bool -> if (v == "true") "✓" else "✗"
                else -> v
            }
        }

    /**
     * 展开 `${key}` / `${row.field}` 模板。找不到的键展开成空串——
     * 面板刚打开、刷新还没回来时按钮照样能画出来。
     */
    fun expand(template: String, data: Map<String, String>, row: Map<String, String> = emptyMap()): String =
        TEMPLATE.replace(template) { m ->
            val key = m.groupValues[1]
            if (key.startsWith("row.")) row[key.removePrefix("row.")].orEmpty() else data[key].orEmpty()
        }

    // 右花括号必须转义：桌面 JVM 认裸 `}`，Android 的 ICU 正则不认，类初始化直接抛错（真机上踩过，单测抓不到，见 RegexPortabilityTest）
    private val TEMPLATE = Regex("""\$\{([A-Za-z0-9_.]+)\}""")
}
