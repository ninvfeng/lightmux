package net.lighttools.lightmux.ops

/**
 * 一个运维插件（`plugin.json` 解析后的样子）。规范全文见 `assets/ops/dev-prompt.md`，
 * 那份文档同时是给 AI 的「一键开发提示词」——**改这里的字段必须同步改它**，
 * `DevPromptTest` 会拿文档里的完整示例跑一遍解析与校验兜底。
 */
data class OpsPlugin(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val author: String,
    val icon: String,
    /** 脚本解释器。默认 `sh`：信创与最小化系统上 bash 不一定有，插件要用 bash 特性得显式声明。 */
    val shell: String,
    val actions: List<OpsAction>,
    val panel: OpsPanel,
    val ai: OpsAi,
    /** 插件包内的全部文本文件，key 为相对路径（`scripts/status.sh`）。远端执行时整包下发。 */
    val files: Map<String, String>,
) {
    fun action(id: String): OpsAction? = actions.firstOrNull { it.id == id }

    /** 内容指纹：远端按它判断插件文件是否需要重新下发。 */
    val fingerprint: String by lazy {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        files.toSortedMap().forEach { (k, v) ->
            md.update(k.toByteArray()); md.update(0); md.update(v.toByteArray()); md.update(0)
        }
        md.update(shell.toByteArray())
        md.digest().joinToString("") { "%02x".format(it) }.take(16)
    }
}

enum class ActionKind { Check, Action }

/**
 * 风险等级决定确认方式：read 直接跑；change 弹确认；danger 必须手输主机名。
 * AI 给出的处理步骤同样落到这三档上（见 [AiDiagnosis]）。
 */
enum class Risk(val id: String) {
    Read("read"), Change("change"), Danger("danger");

    companion object {
        fun of(id: String?): Risk? = entries.firstOrNull { it.id == id }
        fun max(a: Risk, b: Risk): Risk = if (a.ordinal >= b.ordinal) a else b
    }
}

data class OpsAction(
    val id: String,
    val label: String,
    val description: String,
    val kind: ActionKind,
    val risk: Risk,
    /** 需要 root 而登录用户不是 root 时走 sudo。 */
    val root: Boolean,
    val script: String,
    val timeoutSec: Int,
    /** 脚本支持 `LM_DRY_RUN=1` 预演。 */
    val dryRun: Boolean,
    /** 确认框里额外显示的一句话（「会重启 dockerd，运行中的容器会短暂中断」）。 */
    val confirm: String,
    val params: List<OpsParam>,
    /** 不在「操作」区单独列出，只供面板里的修复按钮、表格行按钮或 AI 调用。 */
    val hidden: Boolean,
)

enum class ParamType(val id: String) {
    Text("string"), Multiline("text"), Password("password"), Number("number"), Bool("bool"), Select("select");

    companion object {
        fun of(id: String?): ParamType? = entries.firstOrNull { it.id == id }
    }
}

data class ParamOption(val value: String, val label: String)

data class OpsParam(
    val id: String,
    val label: String,
    val type: ParamType,
    val default: String,
    val required: Boolean,
    val options: List<ParamOption>,
    val pattern: Regex?,
    val placeholder: String,
    val help: String,
    val visibleWhen: WhenExpr?,
)

data class OpsPanel(
    /** 进面板时与下拉刷新时执行的检查动作，它产出的 check / kv / row 喂给各个区块。 */
    val refresh: String?,
    val sections: List<PanelSection>,
)

/** 面板上的一个按钮：动作 + 可带模板的参数（`${row.name}`、`${version}`）。 */
data class ActionRef(val action: String, val label: String?, val params: Map<String, String>)

sealed interface PanelSection {
    val title: String

    data class Stats(override val title: String, val items: List<StatItem>) : PanelSection
    data class Checks(override val title: String) : PanelSection
    data class Table(
        override val title: String,
        val source: String,
        val columns: List<TableColumn>,
        val statusField: String?,
        val rowActions: List<ActionRef>,
        val empty: String,
    ) : PanelSection
    data class Actions(override val title: String, val items: List<ActionRef>) : PanelSection
    data class Text(override val title: String, val text: String) : PanelSection
}

data class StatItem(val label: String, val value: String, val status: String?)

data class TableColumn(val key: String, val label: String)

data class OpsAi(
    /** 诊断前额外执行的检查动作，用来收集日志等上下文；null = 只用面板上已有的数据。 */
    val context: String?,
    /** 给 AI 的服务背景知识（常见故障、关键路径、该优先用哪些动作修复）。 */
    val hint: String,
)

/** 校验问题。[path] 指到具体字段（`actions[2].script`），导入失败时原样列给开发者看。 */
data class PluginIssue(val path: String, val message: String)

sealed interface ParseOutcome {
    data class Ok(val plugin: OpsPlugin, val warnings: List<PluginIssue>) : ParseOutcome
    data class Invalid(val issues: List<PluginIssue>) : ParseOutcome
}
