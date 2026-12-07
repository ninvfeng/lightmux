package net.lighttools.lightmux.ui.ops

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.lighttools.lightmux.R
import net.lighttools.lightmux.ops.ActionRef
import net.lighttools.lightmux.ops.AiDiagnosis
import net.lighttools.lightmux.ops.Inspection
import net.lighttools.lightmux.ops.OpsPlugin
import net.lighttools.lightmux.ui.common.BackButton
import net.lighttools.lightmux.ui.common.ErrorBanner
import net.lighttools.lightmux.ui.common.copyToClipboard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 每个插件最多直接列出几条问题，再多就让用户进面板看——巡检页是总览，不是第二个面板。 */
private const val MAX_PROBLEMS = 4

@Composable
private fun outcomeLabel(o: Inspection.Outcome): String = stringResource(
    when (o) {
        Inspection.Outcome.Ok -> R.string.ops_inspect_outcome_ok
        Inspection.Outcome.Warn -> R.string.ops_inspect_outcome_warn
        Inspection.Outcome.Fail -> R.string.ops_inspect_outcome_fail
        Inspection.Outcome.Unknown -> R.string.ops_inspect_outcome_unknown
        Inspection.Outcome.RunError -> R.string.ops_inspect_outcome_error
        Inspection.Outcome.Absent -> R.string.ops_inspect_outcome_absent
    }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpsInspectScreen(
    vm: OpsInspectViewModel,
    onBack: () -> Unit,
    onOpenPanel: (pluginId: String, pending: ActionRef?) -> Unit,
    onOpenTerminal: (sessionId: String) -> Unit,
    onOpenAiSettings: () -> Unit,
) {
    val context = LocalContext.current
    val copied = stringResource(R.string.ops_copied)
    val summary = vm.summary
    val hasResults = summary != null && !vm.running

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.ops_inspect_title))
                        vm.host?.let { Text(it.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = { copyToClipboard(context, vm.reportMarkdown(), copied) }, enabled = hasResults) {
                        Icon(Icons.Default.ContentCopy, stringResource(R.string.ops_inspect_copy))
                    }
                    IconButton(onClick = vm::openAi, enabled = hasResults) {
                        Icon(Icons.Default.AutoAwesome, stringResource(R.string.ops_inspect_ai))
                    }
                },
            )
        },
    ) { padding ->
        if (vm.missing) {
            Text(stringResource(R.string.ops_plugin_missing), Modifier.padding(padding).padding(16.dp))
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                if (vm.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (summary == null) {
                    Text(
                        stringResource(R.string.ops_inspect_intro),
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    SummaryCard(summary, vm.running, vm.elapsedMs, vm.finishedAt)
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.ops_inspect_scope, vm.selected.size, vm.available.size),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    val all = vm.selected.size == vm.available.size
                    TextButton(onClick = { vm.selectAll(!all) }, enabled = !vm.running && vm.available.isNotEmpty()) {
                        Text(stringResource(if (all) R.string.ops_inspect_select_none else R.string.ops_inspect_select_all))
                    }
                }
                if (vm.available.isEmpty()) EmptyHint(stringResource(R.string.ops_inspect_no_plugins))
            }
            // 坏的排前面：跑完后第一屏就是要处理的服务；没跑过的保持插件库顺序
            val ordered = vm.available.sortedBy { p ->
                (vm.items[p.id] as? InspectItem.Done)?.result?.outcome?.ordinal ?: Inspection.Outcome.entries.size
            }
            ordered.forEach { p ->
                item(key = "p-${p.id}") {
                    PluginResultRow(
                        plugin = p,
                        checked = p.id in vm.selected,
                        enabled = !vm.running,
                        item = vm.items[p.id],
                        onToggle = { vm.toggle(p.id) },
                        onOpenPanel = { onOpenPanel(p.id, null) },
                        onFix = { ref -> onOpenPanel(p.id, ref) },
                    )
                    HorizontalDivider(Modifier.padding(start = 56.dp))
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (vm.running) {
                        OutlinedButton(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ops_inspect_cancel)) }
                    } else {
                        Button(onClick = vm::start, enabled = vm.selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                            Text(
                                if (summary == null) stringResource(R.string.ops_inspect_start, vm.selected.size)
                                else stringResource(R.string.ops_inspect_again, vm.selected.size)
                            )
                        }
                    }
                    if (hasResults) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { copyToClipboard(context, vm.reportMarkdown(), copied) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.ops_inspect_copy_short), maxLines = 1)
                            }
                            OutlinedButton(onClick = vm::openAi, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.ops_inspect_ai), maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }

    if (vm.sudoPrompt) SudoDialog(wrong = vm.sudoWrong, busy = vm.busy, onSubmit = vm::submitSudo, onDismiss = vm::dismissSudo)
    if (vm.aiOpen) {
        InspectAiSheet(
            vm = vm,
            onOpenAiSettings = onOpenAiSettings,
            onGoto = { pluginId, ref -> vm.closeAi(); onOpenPanel(pluginId, ref) },
        )
    }
    vm.commandRequest?.let { c ->
        CommandDialog(c, hostName = vm.host?.name.orEmpty(), onRun = { vm.runCommandInTerminal()?.let(onOpenTerminal) }, onDismiss = vm::dismissCommand)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryCard(summary: Inspection.Summary, running: Boolean, elapsedMs: Long, finishedAt: Long) {
    val overall = summary.overall
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(overall.dot, Modifier.size(14.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    if (running) stringResource(R.string.ops_inspect_running_title)
                    else stringResource(R.string.ops_inspect_overall, outcomeLabel(overall)),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    Inspection.Outcome.Ok, Inspection.Outcome.Warn, Inspection.Outcome.Fail,
                    Inspection.Outcome.Unknown, Inspection.Outcome.RunError, Inspection.Outcome.Absent,
                ).filter { summary.count(it) > 0 }.forEach { o ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(o.dot)
                        Spacer(Modifier.width(4.dp))
                        Text("${outcomeLabel(o)} ${summary.count(o)}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(
                    R.string.ops_inspect_checks,
                    summary.checks.values.sum(),
                    summary.checks["fail"] ?: 0,
                    summary.checks["warn"] ?: 0,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!running && finishedAt > 0) {
                Text(
                    stringResource(
                        R.string.ops_inspect_meta,
                        elapsedMs / 1000.0,
                        SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(finishedAt)),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PluginResultRow(
    plugin: OpsPlugin,
    checked: Boolean,
    enabled: Boolean,
    item: InspectItem?,
    onToggle: () -> Unit,
    onOpenPanel: () -> Unit,
    onFix: (ActionRef) -> Unit,
) {
    val result = (item as? InspectItem.Done)?.result
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onToggle).padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
            Text(plugin.icon.ifBlank { "🧩" }, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(plugin.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                result?.let { r ->
                    val sub = when (r.outcome) {
                        Inspection.Outcome.Absent -> r.absentReason.orEmpty()
                        Inspection.Outcome.RunError -> r.error.orEmpty()
                        else -> Inspection.metrics(r).take(3).joinToString(" · ") { "${it.first} ${it.second}" }
                    }
                    if (sub.isNotBlank()) {
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            when (item) {
                InspectItem.Running -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                InspectItem.Pending -> Text(stringResource(R.string.ops_inspect_pending), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                is InspectItem.Done -> Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(item.result.outcome.dot)
                    Spacer(Modifier.width(4.dp))
                    Text(outcomeLabel(item.result.outcome), style = MaterialTheme.typography.labelMedium, color = statusColor(item.result.outcome.dot))
                }
                null -> Unit
            }
        }
        if (result != null && result.outcome != Inspection.Outcome.Absent) {
            val problems = result.problems
            problems.take(MAX_PROBLEMS).forEach { c -> Row(Modifier.padding(start = 40.dp)) { CheckRow(c, onFix) } }
            val more = problems.size - MAX_PROBLEMS
            Row(Modifier.fillMaxWidth().padding(start = 52.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        more > 0 -> stringResource(R.string.ops_inspect_more, more)
                        problems.isEmpty() && result.outcome != Inspection.Outcome.RunError -> stringResource(R.string.ops_inspect_no_problem)
                        else -> ""
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onOpenPanel) { Text(stringResource(R.string.ops_inspect_open_panel)) }
            }
        }
    }
}

// ---- AI 关联分析 ----------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InspectAiSheet(
    vm: OpsInspectViewModel,
    onOpenAiSettings: () -> Unit,
    onGoto: (pluginId: String, ref: ActionRef) -> Unit,
) {
    val context = LocalContext.current
    val copied = stringResource(R.string.ops_copied)
    ModalBottomSheet(onDismissRequest = vm::closeAi, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ops_inspect_ai), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onOpenAiSettings) { Text(stringResource(R.string.ops_ai_configure)) }
            }
            when (val ai = vm.ai) {
                InspectAi.Idle -> {
                    var question by remember { mutableStateOf("") }
                    Text(stringResource(R.string.ops_inspect_ai_intro), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = question, onValueChange = { question = it },
                        label = { Text(stringResource(R.string.ops_ai_question_hint)) },
                        modifier = Modifier.fillMaxWidth(), minLines = 2,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { vm.analyze(question) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ops_inspect_ai_start)) }
                }
                is InspectAi.Working -> {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(ai.stage, style = MaterialTheme.typography.bodyMedium)
                }
                is InspectAi.Manual -> ManualReply(ai.prompt, vm, onCopy = { copyToClipboard(context, ai.prompt, copied) })
                is InspectAi.Failed -> {
                    ErrorBanner(ai.message)
                    ai.prompt?.let { prompt -> ManualReply(prompt, vm, onCopy = { copyToClipboard(context, prompt, copied) }) }
                    TextButton(onClick = vm::resetAi) { Text(stringResource(R.string.ops_ai_again)) }
                }
                is InspectAi.Done -> CrossAdviceView(ai.advice, onGoto = onGoto, onCommand = vm::requestCommand, onAgain = vm::resetAi)
            }
        }
    }
}

@Composable
private fun ManualReply(prompt: String, vm: OpsInspectViewModel, onCopy: () -> Unit) {
    var reply by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    Text(stringResource(R.string.ops_ai_manual), style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = onCopy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ops_ai_copy_prompt, prompt.length)) }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = reply, onValueChange = { reply = it; failed = false },
        label = { Text(stringResource(R.string.ops_ai_reply_hint)) },
        isError = failed,
        supportingText = if (failed) ({ Text(stringResource(R.string.ops_ai_parse_failed)) }) else null,
        modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
    )
    Button(onClick = { failed = !vm.pasteAiReply(reply) }, enabled = reply.isNotBlank()) { Text(stringResource(R.string.ops_ai_parse)) }
}

@Composable
private fun CrossAdviceView(
    advice: Inspection.CrossAdvice,
    onGoto: (pluginId: String, ref: ActionRef) -> Unit,
    onCommand: (AiDiagnosis.Step.Command) -> Unit,
    onAgain: () -> Unit,
) {
    val sev = when (advice.severity) { "ok" -> "ok"; "critical" -> "fail"; else -> "warn" }
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(sev)
        Spacer(Modifier.width(8.dp))
        Text(advice.summary.ifBlank { "—" }, style = MaterialTheme.typography.titleSmall)
    }
    if (advice.rootCause.isNotBlank()) {
        SectionLabel(stringResource(R.string.ops_inspect_ai_root_cause))
        Text(advice.rootCause, style = MaterialTheme.typography.bodyMedium)
    }
    SectionLabel(stringResource(R.string.ops_ai_steps))
    if (advice.steps.isEmpty()) Text(stringResource(R.string.ops_ai_no_steps), style = MaterialTheme.typography.bodyMedium)
    advice.steps.forEachIndexed { i, cs ->
        val step = cs.step
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}. ${step.title}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                when (step) {
                    is AiDiagnosis.Step.PluginAction -> RiskBadge(step.risk)
                    is AiDiagnosis.Step.Command -> RiskBadge(step.risk)
                    is AiDiagnosis.Step.Note -> Text(stringResource(R.string.ops_ai_note), style = MaterialTheme.typography.labelSmall)
                }
            }
            cs.pluginName?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            if (step.reason.isNotBlank()) {
                Text(step.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when (step) {
                is AiDiagnosis.Step.PluginAction -> {
                    if (step.ref.params.isNotEmpty()) {
                        Text(step.ref.params.entries.joinToString(" ") { "${it.key}=${it.value}" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                    val pid = cs.pluginId
                    if (pid != null) {
                        OutlinedButton(onClick = { onGoto(pid, step.ref) }) {
                            Text(stringResource(R.string.ops_inspect_ai_goto, cs.pluginName ?: pid, step.ref.label ?: step.ref.action), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                is AiDiagnosis.Step.Command -> {
                    Text(step.command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { onCommand(step) }) { Text(stringResource(R.string.ops_run_in_terminal)) }
                }
                is AiDiagnosis.Step.Note -> Unit
            }
        }
        HorizontalDivider()
    }
    TextButton(onClick = onAgain) { Text(stringResource(R.string.ops_ai_again)) }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}
