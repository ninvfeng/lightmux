package net.lighttools.lightmux.ui.ops

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.lighttools.lightmux.R
import net.lighttools.lightmux.ops.ActionRef
import net.lighttools.lightmux.ops.CheckItem
import net.lighttools.lightmux.ops.OpsPlugin
import net.lighttools.lightmux.ops.PanelSection
import net.lighttools.lightmux.ops.ParamForm
import net.lighttools.lightmux.ops.Risk
import net.lighttools.lightmux.ops.RunReport
import net.lighttools.lightmux.ui.theme.Danger
import net.lighttools.lightmux.ui.theme.Success

/**
 * 声明式面板的渲染引擎：插件在 `panel.sections` 里声明「画什么」，这里决定「怎么画」。
 *
 * 不给插件开 WebView 或任意布局：企业插件是别人写的，开了自由布局就要管它的 JS、网络和样式，
 * 而运维面板真正需要的就是「指标 + 检查 + 列表 + 按钮」这几种积木——表达力够用，
 * 插件作者（和替他写的 AI）不用学任何 UI 技术，所有插件长得一致，用户换个插件不用重新学。
 */

val Warn = Color(0xFFE0A030)

@Composable
fun statusColor(status: String?): Color = when (status) {
    "ok" -> Success
    "warn" -> Warn
    "fail" -> Danger
    "info" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.outline
}

@Composable
fun StatusDot(status: String?, modifier: Modifier = Modifier) {
    Box(modifier.size(9.dp).background(statusColor(status), CircleShape))
}

@Composable
fun riskLabel(risk: Risk): String = stringResource(
    when (risk) {
        Risk.Read -> R.string.ops_risk_read
        Risk.Change -> R.string.ops_risk_change
        Risk.Danger -> R.string.ops_risk_danger
    }
)

@Composable
fun RiskBadge(risk: Risk) {
    val color = when (risk) {
        Risk.Read -> MaterialTheme.colorScheme.outline
        Risk.Change -> Warn
        Risk.Danger -> Danger
    }
    Surface(color = color.copy(alpha = 0.15f), contentColor = color, shape = RoundedCornerShape(4.dp)) {
        Text(riskLabel(risk), Modifier.padding(horizontal = 6.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun SectionTitle(text: String) {
    if (text.isBlank()) return
    Text(
        text,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun PanelSectionView(
    section: PanelSection,
    plugin: OpsPlugin,
    report: RunReport?,
    onAction: (ActionRef, Map<String, String>) -> Unit,
) {
    val data = report?.kv.orEmpty()
    when (section) {
        is PanelSection.Stats -> StatsSection(section, data)
        is PanelSection.Checks -> ChecksSection(
            title = section.title.ifBlank { stringResource(R.string.ops_section_checks) },
            checks = report?.checks.orEmpty(),
            loaded = report != null,
            onFix = { onAction(it, emptyMap()) },
        )
        is PanelSection.Table -> TableSection(section, report, onAction)
        is PanelSection.Actions -> ActionsSection(section.title.ifBlank { stringResource(R.string.ops_section_actions) }, section.items, plugin) {
            onAction(it, emptyMap())
        }
        is PanelSection.Text -> {
            SectionTitle(section.title)
            Text(
                ParamForm.expand(section.text, data),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatsSection(section: PanelSection.Stats, data: Map<String, String>) {
    SectionTitle(section.title)
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = 2,
    ) {
        section.items.forEach { item ->
            val value = ParamForm.expand(item.value, data).ifBlank { "—" }
            val status = item.status?.let { ParamForm.expand(it, data) }?.ifBlank { null }
            Surface(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (status != null) {
                            StatusDot(status)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(item.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        value,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun ChecksSection(title: String, checks: List<CheckItem>, loaded: Boolean, onFix: ((ActionRef) -> Unit)?) {
    SectionTitle(title)
    if (checks.isEmpty()) {
        EmptyHint(if (loaded) stringResource(R.string.ops_no_checks) else stringResource(R.string.ops_loading))
        return
    }
    // 坏的排前面：一屏之内先看到要处理的
    val order = mapOf("fail" to 0, "warn" to 1, "unknown" to 2, "info" to 3, "ok" to 4)
    checks.sortedBy { order[it.status] ?: 5 }.forEach { c -> CheckRow(c, onFix) }
}

@Composable
fun CheckRow(c: CheckItem, onFix: ((ActionRef) -> Unit)?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(c.status)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(c.title, style = MaterialTheme.typography.bodyMedium)
            if (c.detail.isNotBlank()) {
                Text(
                    c.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val fix = c.fix
        if (fix != null && onFix != null) {
            OutlinedButton(onClick = { onFix(fix) }, modifier = Modifier.padding(start = 6.dp)) {
                Text(fix.label ?: stringResource(R.string.ops_fix), maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TableSection(
    section: PanelSection.Table,
    report: RunReport?,
    onAction: (ActionRef, Map<String, String>) -> Unit,
) {
    SectionTitle(section.title)
    val rows = report?.tables?.get(section.source).orEmpty()
    if (rows.isEmpty()) {
        EmptyHint(
            if (report == null) stringResource(R.string.ops_loading)
            else section.empty.ifBlank { stringResource(R.string.ops_no_data) }
        )
        return
    }
    val first = section.columns.first()
    val rest = section.columns.drop(1)
    rows.forEach { row ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                section.statusField?.let { StatusDot(row[it]); Spacer(Modifier.width(8.dp)) }
                Text(
                    row[first.key].orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (rest.isNotEmpty()) {
                Text(
                    rest.joinToString(" · ") { row[it.key].orEmpty() },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (section.rowActions.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    section.rowActions.forEach { ref ->
                        TextButton(onClick = { onAction(ref, row) }) { Text(ref.label ?: ref.action, fontSize = 13.sp) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionsSection(title: String, items: List<ActionRef>, plugin: OpsPlugin, onClick: (ActionRef) -> Unit) {
    if (items.isEmpty()) return
    SectionTitle(title)
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { ref ->
            val action = plugin.action(ref.action) ?: return@forEach
            val color = when (action.risk) {
                Risk.Danger -> Danger
                else -> MaterialTheme.colorScheme.primary
            }
            OutlinedButton(onClick = { onClick(ref) }) {
                Text(ref.label ?: action.label, color = color)
            }
        }
    }
}

@Composable
fun EmptyHint(text: String) {
    Text(
        text,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 任务日志：等宽、可选中复制。长日志只渲染尾部，前面的给一个「已省略」提示。 */
@Composable
fun LogBlock(lines: List<String>, dropped: Int, modifier: Modifier = Modifier) {
    val shown = if (lines.size > LOG_RENDER_LINES) lines.takeLast(LOG_RENDER_LINES) else lines
    val omitted = dropped + (lines.size - shown.size)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
    ) {
        androidx.compose.foundation.text.selection.SelectionContainer {
            Column(Modifier.padding(8.dp)) {
                if (omitted > 0) {
                    Text(stringResource(R.string.ops_log_omitted, omitted), style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.height(4.dp))
                }
                Text(
                    shown.joinToString("\n").ifEmpty { "…" },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                )
            }
        }
    }
}

private const val LOG_RENDER_LINES = 400
