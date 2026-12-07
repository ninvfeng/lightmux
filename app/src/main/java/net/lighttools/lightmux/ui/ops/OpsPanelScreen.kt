package net.lighttools.lightmux.ui.ops

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.lighttools.lightmux.R
import net.lighttools.lightmux.ops.ActionRef
import net.lighttools.lightmux.ops.AiDiagnosis
import net.lighttools.lightmux.ops.JobPhase
import net.lighttools.lightmux.ops.JobState
import net.lighttools.lightmux.ops.OpsJob
import net.lighttools.lightmux.ops.OpsParam
import net.lighttools.lightmux.ops.PanelSection
import net.lighttools.lightmux.ops.ParamForm
import net.lighttools.lightmux.ops.ParamType
import net.lighttools.lightmux.ops.Risk
import net.lighttools.lightmux.ui.common.BackButton
import net.lighttools.lightmux.ui.common.ErrorBanner
import net.lighttools.lightmux.ui.common.copyToClipboard
import net.lighttools.lightmux.ui.theme.Danger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpsPanelScreen(
    vm: OpsPanelViewModel,
    onBack: () -> Unit,
    onOpenTerminal: (sessionId: String) -> Unit,
    onOpenAiSettings: () -> Unit,
) {
    val plugin = vm.plugin
    val host = vm.host
    val jobs by vm.runner.jobs.collectAsState()
    val myJobs = jobs.filter { it.host.id == vm.hostId && it.plugin.id == vm.pluginId }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            listOfNotNull(plugin?.icon?.ifBlank { null }, plugin?.name).joinToString(" ").ifEmpty { stringResource(R.string.ops_title) },
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        host?.let {
                            Text(it.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = vm::openAi, enabled = plugin != null) {
                        Icon(Icons.Default.AutoAwesome, stringResource(R.string.ops_ai))
                    }
                    IconButton(onClick = vm::refresh, enabled = !vm.refreshing && plugin?.panel?.refresh != null) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.ops_refresh))
                    }
                },
            )
        },
    ) { padding ->
        if (vm.missing) {
            Text(stringResource(R.string.ops_plugin_missing), Modifier.padding(padding).padding(16.dp))
            return@Scaffold
        }
        if (plugin == null) return@Scaffold
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                if (vm.refreshing || vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                vm.refreshError?.let { ErrorBanner(it, actionLabel = stringResource(R.string.ops_refresh), onAction = vm::refresh) }
                vm.error?.let { ErrorBanner(it, actionLabel = stringResource(R.string.ok), onAction = vm::clearError) }
            }
            // 任务放在最上面：刚点了「安装」退出去再回来，第一眼要看到它还在跑。
            // 不按运行中 / 已结束分组——分组得读 state.value，任务结束时列表不会重组，分组就错了
            if (myJobs.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.ops_recent_jobs)) }
                myJobs.take(5).forEach { job -> item(key = "job-${job.id}") { JobRow(job) { vm.showJob(job.id) } } }
            }
            val sections = plugin.panel.sections.ifEmpty {
                // 没写面板的插件给一个默认布局：检查结果 + 全部可见动作
                listOfNotNull(
                    plugin.panel.refresh?.let { PanelSection.Checks("") },
                    PanelSection.Actions("", plugin.actions.filter { !it.hidden }.map { ActionRef(it.id, null, emptyMap()) }),
                )
            }
            sections.forEachIndexed { i, section ->
                item(key = "s$i") {
                    PanelSectionView(section, plugin, vm.report) { ref, row -> vm.open(ref, origin = "panel", row = row) }
                }
            }
            // 面板没列出、又没标 hidden 的动作补在最后，免得写了却点不到
            val listed = sections.filterIsInstance<PanelSection.Actions>().flatMap { s -> s.items.map { it.action } }.toSet()
            val extra = plugin.actions.filter { !it.hidden && it.id !in listed && it.id != plugin.panel.refresh }
            if (extra.isNotEmpty() && plugin.panel.sections.isNotEmpty()) {
                item {
                    ActionsSection(stringResource(R.string.ops_more_actions), extra.map { ActionRef(it.id, null, emptyMap()) }, plugin) {
                        vm.open(it, origin = "panel")
                    }
                }
            }
            if (vm.refreshedAt > 0) {
                item {
                    EmptyHint(stringResource(R.string.ops_refreshed_at, SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(vm.refreshedAt))))
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    vm.form?.let { f -> ParamFormDialog(f, onChange = vm::updateForm, onSubmit = vm::submitForm, onDismiss = vm::dismissForm) }
    vm.confirm?.let { c -> ConfirmDialog(c, hostName = host?.name.orEmpty(), onRun = vm::execute, onDismiss = vm::dismissConfirm) }
    vm.sudoRetry?.let { SudoDialog(wrong = vm.sudoWrong, busy = vm.busy, onSubmit = vm::submitSudo, onDismiss = vm::dismissSudo) }
    vm.checkSheet?.let { CheckResultSheet(it, onFix = { ref -> vm.dismissCheck(); vm.open(ref, origin = "fix") }, onDismiss = vm::dismissCheck) }
    vm.jobSheet?.let { id ->
        jobs.firstOrNull { it.id == id }?.let { job ->
            JobSheet(
                job = job,
                onCancel = { vm.cancelJob(job) },
                onAi = { vm.dismissJob(); vm.diagnose(null, job) },
                onDismiss = vm::dismissJob,
            )
        }
    }
    if (vm.aiOpen) AiSheet(vm, onOpenAiSettings = onOpenAiSettings)
    vm.commandRequest?.let { c ->
        CommandDialog(c, hostName = host?.name.orEmpty(), onRun = { vm.runCommandInTerminal()?.let(onOpenTerminal) }, onDismiss = vm::dismissCommand)
    }
}

@Composable
private fun phaseText(s: JobState): String = when (s.phase) {
    JobPhase.Running -> stringResource(if (s.reconnecting) R.string.ops_job_reconnecting else R.string.ops_job_running)
    JobPhase.Succeeded -> stringResource(R.string.ops_job_succeeded)
    JobPhase.AlreadyDone -> stringResource(R.string.ops_job_already)
    JobPhase.Precondition -> stringResource(R.string.ops_job_precondition)
    JobPhase.Failed -> stringResource(R.string.ops_job_failed, s.exitCode ?: -1)
    JobPhase.Cancelled -> stringResource(R.string.ops_job_cancelled)
    JobPhase.Lost -> stringResource(R.string.ops_job_lost)
}

private fun phaseStatus(s: JobState): String = when (s.phase) {
    JobPhase.Running -> "info"
    JobPhase.Succeeded, JobPhase.AlreadyDone -> "ok"
    JobPhase.Precondition, JobPhase.Cancelled -> "warn"
    JobPhase.Failed, JobPhase.Lost -> "fail"
}

@Composable
private fun JobRow(job: OpsJob, onClick: () -> Unit) {
    val s by job.state.collectAsState()
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(phaseStatus(s))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                job.action.label + if (job.dryRun) "（${stringResource(R.string.ops_dry_run)}）" else "",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(job.startedAt)) + " · " + phaseText(s) +
                    (s.report.progress?.takeIf { !s.finished }?.let { " · $it%" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---- 参数表单 ------------------------------------------------------------------

@Composable
private fun ParamFormDialog(
    f: FormRequest,
    onChange: (Map<String, String>) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val errors = ParamForm.validate(f.action.params, f.values).associateBy { it.paramId }
    var touched by remember(f.action.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(f.action.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (f.action.description.isNotBlank()) {
                    Text(f.action.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                }
                ParamForm.visible(f.action.params, f.values).forEach { p ->
                    ParamField(p, f.values[p.id].orEmpty(), if (touched) errors[p.id]?.message else null) { v ->
                        onChange(f.values + (p.id to v))
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { touched = true; if (errors.isEmpty()) onSubmit() }) { Text(stringResource(R.string.ops_next)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ParamField(p: OpsParam, value: String, error: String?, onChange: (String) -> Unit) {
    when (p.type) {
        ParamType.Bool -> Row(
            Modifier.fillMaxWidth().clickable { onChange(if (value == "true") "false" else "true") },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(p.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(checked = value == "true", onCheckedChange = { onChange(it.toString()) })
        }
        ParamType.Select -> Column {
            Text(p.label, style = MaterialTheme.typography.labelLarge)
            p.options.forEach { o ->
                Row(
                    Modifier.fillMaxWidth().selectable(selected = value == o.value, onClick = { onChange(o.value) }, role = Role.RadioButton),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = value == o.value, onClick = null)
                    Spacer(Modifier.width(6.dp))
                    Text(o.label, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        else -> OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(p.label) },
            placeholder = if (p.placeholder.isNotBlank()) ({ Text(p.placeholder) }) else null,
            singleLine = p.type != ParamType.Multiline,
            minLines = if (p.type == ParamType.Multiline) 3 else 1,
            isError = error != null,
            visualTransformation = if (p.type == ParamType.Password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = when (p.type) {
                    ParamType.Number -> KeyboardType.Number
                    ParamType.Password -> KeyboardType.Password
                    else -> KeyboardType.Text
                },
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    val hint = error ?: p.help.ifBlank { null }
    if (hint != null) {
        Text(
            hint,
            style = MaterialTheme.typography.bodySmall,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---- 确认 --------------------------------------------------------------------

@Composable
private fun ConfirmDialog(c: ConfirmRequest, hostName: String, onRun: (dryRun: Boolean) -> Unit, onDismiss: () -> Unit) {
    val danger = c.action.risk == Risk.Danger
    var typed by remember(c) { mutableStateOf("") }
    val unlocked = !danger || typed.trim() == hostName
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ops_confirm_title, c.action.label)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ops_confirm_host, hostName), Modifier.weight(1f))
                    RiskBadge(c.action.risk)
                }
                if (c.origin == "ai") {
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.ops_from_ai), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                val summary = ParamForm.summary(c.action.params, c.values)
                if (summary.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    summary.forEach { (k, v) ->
                        Text("$k：${v.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (c.action.confirm.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(c.action.confirm, style = MaterialTheme.typography.bodyMedium, color = if (danger) Danger else Warn)
                }
                if (danger) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.ops_danger_hint, hostName)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Row {
                if (c.action.dryRun) {
                    TextButton(onClick = { onRun(true) }) { Text(stringResource(R.string.ops_dry_run)) }
                }
                Button(
                    onClick = { onRun(false) },
                    enabled = unlocked,
                    colors = if (danger) ButtonDefaults.buttonColors(containerColor = Danger) else ButtonDefaults.buttonColors(),
                ) { Text(stringResource(R.string.ops_run)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun SudoDialog(wrong: Boolean, busy: Boolean, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ops_sudo_title)) },
        text = {
            Column {
                Text(stringResource(R.string.ops_sudo_message), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it },
                    singleLine = true,
                    isError = wrong,
                    label = { Text(stringResource(R.string.ops_password)) },
                    supportingText = if (wrong) ({ Text(stringResource(R.string.ops_sudo_wrong)) }) else null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(pw) }, enabled = pw.isNotEmpty() && !busy) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun CommandDialog(c: CommandRequest, hostName: String, onRun: () -> Unit, onDismiss: () -> Unit) {
    val danger = c.risk == Risk.Danger
    var typed by remember(c) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ops_ai_command_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    RiskBadge(c.risk)
                }
                Spacer(Modifier.height(6.dp))
                LogBlock(listOf(c.command), 0)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.ops_ai_command_message), style = MaterialTheme.typography.bodySmall)
                if (danger) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = typed, onValueChange = { typed = it }, singleLine = true,
                        label = { Text(stringResource(R.string.ops_danger_hint, hostName)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onRun,
                enabled = !danger || typed.trim() == hostName,
                colors = if (danger) ButtonDefaults.buttonColors(containerColor = Danger) else ButtonDefaults.buttonColors(),
            ) { Text(stringResource(R.string.ops_run)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ---- 结果 / 任务 ----------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CheckResultSheet(s: CheckSheet, onFix: (ActionRef) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
            Text(s.title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
            when {
                s.error != null -> ErrorBanner(s.error, Modifier.padding(top = 8.dp))
                s.report == null -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                    EmptyHint(stringResource(R.string.ops_check_running))
                }
                else -> {
                    if (s.exitCode != null && s.exitCode != 0) EmptyHint(stringResource(R.string.ops_exit_code, s.exitCode))
                    if (s.report.checks.isNotEmpty()) ChecksSection("", s.report.checks, true, onFix)
                    val plain = s.report.log
                    if (plain.isNotEmpty()) {
                        LogBlock(plain, s.report.droppedLines, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JobSheet(job: OpsJob, onCancel: () -> Unit, onAi: () -> Unit, onDismiss: () -> Unit) {
    val s by job.state.collectAsState()
    val scroll = rememberScrollState()
    // 跑着的时候跟着日志走到底；用户往上翻了就不打扰
    LaunchedEffect(s.report.log.size) {
        if (!s.finished && scroll.maxValue - scroll.value < 400) scroll.animateScrollTo(scroll.maxValue)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(phaseStatus(s))
                Spacer(Modifier.width(8.dp))
                Text(
                    job.action.label + if (job.dryRun) "（${stringResource(R.string.ops_dry_run)}）" else "",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(phaseText(s), style = MaterialTheme.typography.labelMedium, color = statusColor(phaseStatus(s)))
            }
            Text("${job.host.name} · ${job.plugin.name}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!s.finished) {
                Spacer(Modifier.height(8.dp))
                val p = s.report.progress
                if (p != null) LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            s.report.steps.lastOrNull()?.let {
                Spacer(Modifier.height(6.dp))
                Text("▶ $it", style = MaterialTheme.typography.bodyMedium)
            }
            s.report.result?.let { r ->
                Spacer(Modifier.height(6.dp))
                Text(r.message, style = MaterialTheme.typography.bodyMedium, color = statusColor(r.status))
            }
            Spacer(Modifier.height(8.dp))
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(scroll)) {
                LogBlock(s.report.log, s.report.droppedLines)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!s.finished) {
                    OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.ops_cancel_job), color = Danger) }
                }
                if (s.phase == JobPhase.Failed || s.phase == JobPhase.Lost || s.phase == JobPhase.Precondition) {
                    Button(onClick = onAi) {
                        Icon(Icons.Default.AutoAwesome, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.ops_ai_analyze_failure))
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.ops_close)) }
            }
        }
    }
}

// ---- AI ----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiSheet(vm: OpsPanelViewModel, onOpenAiSettings: () -> Unit) {
    val context = LocalContext.current
    val copied = stringResource(R.string.ops_copied)
    ModalBottomSheet(onDismissRequest = vm::closeAi, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ops_ai), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onOpenAiSettings) { Text(stringResource(R.string.ops_ai_configure)) }
            }
            when (val ai = vm.ai) {
                AiState.Idle -> {
                    var question by remember { mutableStateOf("") }
                    Text(stringResource(R.string.ops_ai_intro), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = question, onValueChange = { question = it },
                        label = { Text(stringResource(R.string.ops_ai_question_hint)) },
                        modifier = Modifier.fillMaxWidth(), minLines = 2,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { vm.diagnose(question) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ops_ai_start)) }
                }
                is AiState.Working -> {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(ai.stage, style = MaterialTheme.typography.bodyMedium)
                }
                is AiState.Manual -> ManualAi(ai.prompt, vm, onCopy = { copyToClipboard(context, ai.prompt, copied) })
                is AiState.Failed -> {
                    ErrorBanner(ai.message)
                    ai.prompt?.let { prompt -> ManualAi(prompt, vm, onCopy = { copyToClipboard(context, prompt, copied) }) }
                    TextButton(onClick = vm::resetAi) { Text(stringResource(R.string.ops_ai_again)) }
                }
                is AiState.Done -> AdviceView(ai.advice, onRun = vm::runAiStep, onAgain = vm::resetAi)
            }
        }
    }
}

@Composable
private fun ManualAi(prompt: String, vm: OpsPanelViewModel, onCopy: () -> Unit) {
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
private fun AdviceView(advice: AiDiagnosis.Advice, onRun: (AiDiagnosis.Step) -> Unit, onAgain: () -> Unit) {
    val sev = when (advice.severity) { "ok" -> "ok"; "critical" -> "fail"; else -> "warn" }
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(sev)
        Spacer(Modifier.width(8.dp))
        Text(advice.summary.ifBlank { "—" }, style = MaterialTheme.typography.titleSmall)
    }
    if (advice.rootCause.isNotBlank()) {
        SectionTitleInline(stringResource(R.string.ops_ai_root_cause))
        Text(advice.rootCause, style = MaterialTheme.typography.bodyMedium)
    }
    SectionTitleInline(stringResource(R.string.ops_ai_steps))
    if (advice.steps.isEmpty()) Text(stringResource(R.string.ops_ai_no_steps), style = MaterialTheme.typography.bodyMedium)
    advice.steps.forEachIndexed { i, step ->
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}. ${step.title}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                when (step) {
                    is AiDiagnosis.Step.PluginAction -> RiskBadge(step.risk)
                    is AiDiagnosis.Step.Command -> RiskBadge(step.risk)
                    is AiDiagnosis.Step.Note -> Text(stringResource(R.string.ops_ai_note), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (step.reason.isNotBlank()) {
                Text(step.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (step is AiDiagnosis.Step.Command) {
                Text(step.command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            if (step is AiDiagnosis.Step.PluginAction && step.ref.params.isNotEmpty()) {
                Text(step.ref.params.entries.joinToString(" ") { "${it.key}=${it.value}" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            if (step !is AiDiagnosis.Step.Note) {
                OutlinedButton(onClick = { onRun(step) }) {
                    Text(
                        if (step is AiDiagnosis.Step.PluginAction) step.ref.label ?: step.ref.action
                        else stringResource(R.string.ops_run_in_terminal)
                    )
                }
            }
        }
        HorizontalDivider()
    }
    TextButton(onClick = onAgain) { Text(stringResource(R.string.ops_ai_again)) }
}

@Composable
private fun SectionTitleInline(text: String) {
    Text(
        text,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}
