package net.lighttools.lightmux.ops

/**
 * 脚本 → App 的结构化回报协议。
 *
 * 脚本的 stdout 里，以 `__LM_EV__:<type>:<json>` 开头的行是事件，其余都是普通日志。
 * 插件作者不手写这些行，`lm.sh` 的 `lm_check / lm_kv / lm_row / lm_step / lm_result` 会生成。
 * 前缀沿用 tmux 侧通道 `__LM_RC__` 的约定：足够怪，正常程序输出撞不上。
 */
object OpsEvents {

    const val PREFIX = "__LM_EV__:"

    sealed interface Event {
        data class Log(val text: String) : Event
        data class Step(val title: String) : Event
        data class Progress(val percent: Int) : Event
        data class Check(val item: CheckItem) : Event
        data class Kv(val key: String, val value: String) : Event
        data class Row(val table: String, val cells: Map<String, String>) : Event
        data class Result(val status: String, val message: String) : Event
    }

    /**
     * 解析一行。事件行写坏了（JSON 不合法、缺字段）**退化成普通日志原样显示**，
     * 不静默吞掉——和 tmux 侧通道「Malformed 不伪装成空」是同一条纪律：
     * 开发者得看得见自己哪一行没被认出来。
     */
    fun parseLine(line: String): Event {
        if (!line.startsWith(PREFIX)) return Event.Log(line)
        val rest = line.substring(PREFIX.length)
        val sep = rest.indexOf(':')
        if (sep <= 0) return Event.Log(line)
        val type = rest.substring(0, sep)
        val obj = runCatching { Json.parseObject(rest.substring(sep + 1)) }.getOrNull() ?: return Event.Log(line)
        return when (type) {
            "step" -> obj.str("title")?.let { Event.Step(it) }
            "progress" -> obj.long("percent")?.let { Event.Progress(it.toInt().coerceIn(0, 100)) }
            "check" -> parseCheck(obj)?.let { Event.Check(it) }
            "kv" -> obj.str("key")?.let { Event.Kv(it, scalar(obj["value"])) }
            "row" -> {
                val table = obj.str("table")
                val cells = obj.obj("cells")?.mapValues { (_, v) -> scalar(v) }
                if (table == null || cells == null) null else Event.Row(table, cells)
            }
            "result" -> Event.Result(obj.str("status") ?: "info", obj.str("message").orEmpty())
            else -> null
        } ?: Event.Log(line)
    }

    private fun scalar(v: Any?): String = when (v) {
        null -> ""
        is String -> v
        else -> Json.stringify(v)
    }

    private fun parseCheck(obj: Map<String, Any?>): CheckItem? {
        val id = obj.str("id") ?: return null
        val status = obj.str("status")?.takeIf { it in PluginParser.STATUSES } ?: "unknown"
        val fix = obj.obj("fix")?.let { f ->
            f.str("action")?.let { action ->
                ActionRef(
                    action = action,
                    label = f.str("label"),
                    params = f.obj("params").orEmpty().mapValues { (_, v) -> scalar(v) },
                )
            }
        }
        return CheckItem(id, status, obj.str("title") ?: id, obj.str("detail").orEmpty(), fix)
    }
}

data class CheckItem(
    val id: String,
    /** ok / warn / fail / unknown / info。**采不到就是 unknown**，不能当 ok——延续监控页「不拿 0 充数」。 */
    val status: String,
    val title: String,
    val detail: String,
    /** 一键修复：点了走与面板按钮相同的确认与执行流程，修复动作是插件声明过的，不是任意命令。 */
    val fix: ActionRef?,
)

/** 退出码约定（与 `lm.sh` 文档一致）。 */
enum class ExitMeaning {
    Ok, AlreadyDone, Precondition, Failed;

    companion object {
        fun of(code: Int): ExitMeaning = when (code) {
            0 -> Ok
            10 -> AlreadyDone
            20 -> Precondition
            else -> Failed
        }
    }
}

/**
 * 一次运行累积出来的全部结果。检查动作和动作任务共用：面板读 checks / kv / tables，任务页读 log / steps。
 *
 * 不可变 + [plus] 返回新对象，给 Compose 的 StateFlow 用。日志按行数封顶：
 * `apt-get` 一跑几千行，全留着就是一份跟着轮询无限长大的列表。
 */
data class RunReport(
    val checks: List<CheckItem> = emptyList(),
    val kv: Map<String, String> = emptyMap(),
    val tables: Map<String, List<Map<String, String>>> = emptyMap(),
    val steps: List<String> = emptyList(),
    val progress: Int? = null,
    val result: OpsEvents.Event.Result? = null,
    val log: List<String> = emptyList(),
    val droppedLines: Int = 0,
) {
    operator fun plus(e: OpsEvents.Event): RunReport = when (e) {
        is OpsEvents.Event.Log -> appendLog(e.text)
        is OpsEvents.Event.Step -> copy(steps = steps + e.title).appendLog("▶ ${e.title}")
        is OpsEvents.Event.Progress -> copy(progress = e.percent)
        // 同一个 id 后报的覆盖先报的：脚本可以先报 unknown、查清楚再补一条
        is OpsEvents.Event.Check -> copy(checks = checks.filterNot { it.id == e.item.id } + e.item)
        is OpsEvents.Event.Kv -> copy(kv = kv + (e.key to e.value))
        is OpsEvents.Event.Row -> copy(tables = tables + (e.table to (tables[e.table].orEmpty() + e.cells)))
        is OpsEvents.Event.Result -> copy(result = e).appendLog("■ ${e.message}")
    }

    fun plusLines(lines: List<String>): RunReport = lines.fold(this) { acc, l -> acc + OpsEvents.parseLine(l) }

    private fun appendLog(line: String): RunReport {
        val next = log + line
        return if (next.size <= MAX_LOG_LINES) copy(log = next)
        else copy(log = next.drop(next.size - MAX_LOG_LINES), droppedLines = droppedLines + (next.size - MAX_LOG_LINES))
    }

    /** 最差的检查状态，给面板标题和 AI 用。 */
    val worst: String
        get() = when {
            checks.any { it.status == "fail" } -> "fail"
            checks.any { it.status == "warn" } -> "warn"
            checks.any { it.status == "unknown" } -> "unknown"
            checks.isEmpty() -> "unknown"
            else -> "ok"
        }

    companion object {
        const val MAX_LOG_LINES = 3000
    }
}

/**
 * 把字节流切成完整的行。
 *
 * 轮询拿到的是任意字节切片：一个汉字的三个字节可能被切在两次轮询之间，按块直接解码就是乱码；
 * 一行也可能只到一半。所以只吐出到最后一个 `\n` 为止的部分，剩下的留到下一次。
 */
class LineAssembler {
    private var carry = ByteArray(0)

    fun feed(bytes: ByteArray): List<String> {
        val all = carry + bytes
        val lastNl = all.lastIndexOf('\n'.code.toByte())
        if (lastNl < 0) { carry = all; return emptyList() }
        carry = all.copyOfRange(lastNl + 1, all.size)
        return String(all, 0, lastNl, Charsets.UTF_8).split('\n').map { it.removeSuffix("\r") }
    }

    /** 任务结束时把没带换行的最后半行也吐出来。 */
    fun flush(): List<String> {
        if (carry.isEmpty()) return emptyList()
        val s = String(carry, Charsets.UTF_8)
        carry = ByteArray(0)
        return listOf(s)
    }
}
