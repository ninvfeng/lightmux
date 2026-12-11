package net.lighttools.lightmux.ui.ops

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import net.lighttools.lightmux.R
import net.lighttools.lightmux.ops.ImportResult
import net.lighttools.lightmux.ops.InstalledPlugin
import net.lighttools.lightmux.ops.OpsAudit
import net.lighttools.lightmux.ops.PluginPackage
import net.lighttools.lightmux.ops.PluginParser
import net.lighttools.lightmux.ops.PluginRepository
import net.lighttools.lightmux.ops.PluginSource
import net.lighttools.lightmux.ui.common.BackButton
import net.lighttools.lightmux.ui.common.ConfirmDialog
import net.lighttools.lightmux.ui.common.copyToClipboard
import net.lighttools.lightmux.ui.theme.Danger

class OpsPluginsViewModel(val repo: PluginRepository, private val audit: OpsAudit) : ViewModel() {

    var busy by mutableStateOf(false); private set
    var result by mutableStateOf<ImportResult?>(null); private set

    init {
        viewModelScope.launch { repo.ensureLoaded() }
    }

    private fun run(block: suspend () -> ImportResult) {
        busy = true
        viewModelScope.launch {
            result = try { block() } catch (e: Exception) { ImportResult.Failed(e.message ?: e.javaClass.simpleName) }
            busy = false
        }
    }

    fun importZip(uri: Uri) = run { repo.importZip(uri) }
    fun importFolder(uri: Uri) = run { repo.importFolder(uri) }
    fun importText(text: String) = run { repo.importText(text) }
    fun importUrl(url: String) = run { repo.importUrl(url) }
    fun importBundleFile(uri: Uri) = run { repo.importBundleFile(uri) }
    fun importBundleUrl(url: String) = run { repo.importBundleUrl(url) }
    fun importBundleText(text: String) = run { repo.importBundleText(text) }
    fun reimport(id: String) = run { repo.reimport(id) }

    fun exportJson(id: String, onDone: (String?) -> Unit) {
        viewModelScope.launch { onDone(repo.exportSingleFileJson(id)) }
    }

    fun delete(id: String) {
        viewModelScope.launch { repo.delete(id) }
    }

    fun deleteBroken(dir: String) {
        viewModelScope.launch { repo.deleteBroken(dir) }
    }

    fun dismissResult() { result = null }

    fun auditText(): String = audit.readAll().joinToString("\n")
}

/**
 * 插件库。两个入口共用：从主机菜单进来（[hostId] 非空）时点插件进它的面板；
 * 从设置进来时只做管理——导入、热重载、删除、复制开发提示词。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpsPluginsScreen(
    vm: OpsPluginsViewModel,
    hostName: String?,
    onBack: () -> Unit,
    onOpenPlugin: ((pluginId: String) -> Unit)?,
    onInspect: (() -> Unit)?,
    onOpenAiSettings: () -> Unit,
) {
    val context = LocalContext.current
    val installed by vm.repo.installed.collectAsState()
    val broken by vm.repo.broken.collectAsState()
    val copied = stringResource(R.string.ops_copied)
    val exportFailed = stringResource(R.string.ops_export_failed)
    var pendingDelete by remember { mutableStateOf<InstalledPlugin?>(null) }
    var inspecting by remember { mutableStateOf<InstalledPlugin?>(null) }
    var showAudit by remember { mutableStateOf(false) }
    var showUrlImport by remember { mutableStateOf(false) }
    var showBundleImport by remember { mutableStateOf(false) }
    var showDevPrompt by remember { mutableStateOf(false) }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importZip) }
    val bundlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importBundleFile) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::importFolder) }
    val emptyClipboard = stringResource(R.string.ops_clipboard_empty)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.ops_title))
                        hostName?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = { showAudit = true }) { Icon(Icons.Default.History, stringResource(R.string.ops_audit)) }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            // 从主机进来才有巡检入口：巡检要对着一台具体的机器跑
            if (onInspect != null) {
                item {
                    ToolRow(Icons.Default.FactCheck, stringResource(R.string.ops_inspect_entry), stringResource(R.string.ops_inspect_entry_desc), onInspect)
                    HorizontalDivider()
                }
            }
            items(installed, key = { it.plugin.id }) { p ->
                PluginRow(
                    p = p,
                    onClick = onOpenPlugin?.let { open -> { open(p.plugin.id) } } ?: { inspecting = p },
                    onDetails = { inspecting = p },
                    onReload = { vm.reimport(p.plugin.id) },
                    onDelete = { pendingDelete = p },
                )
            }
            items(broken, key = { "broken-${it.dirName}" }) { b ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.ops_broken, b.dirName), color = Danger)
                        Text(b.issues.joinToString("\n") { "${it.path}: ${it.message}" }, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { vm.deleteBroken(b.dirName) }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                }
            }
            item {
                HorizontalDivider(Modifier.padding(top = 8.dp))
                SectionTitle(stringResource(R.string.ops_import_section))
                ToolRow(Icons.Default.FolderZip, stringResource(R.string.ops_import_zip), stringResource(R.string.ops_import_zip_desc)) {
                    zipPicker.launch(arrayOf("application/zip", "application/json", "application/octet-stream", "*/*"))
                }
                ToolRow(Icons.Default.Folder, stringResource(R.string.ops_import_folder), stringResource(R.string.ops_import_folder_desc)) {
                    folderPicker.launch(null)
                }
                ToolRow(Icons.Default.ContentPaste, stringResource(R.string.ops_import_clipboard), stringResource(R.string.ops_import_clipboard_desc)) {
                    val text = readClipboard(context)
                    if (text.isNullOrBlank()) copyToClipboardToast(context, emptyClipboard) else vm.importText(text)
                }
                ToolRow(Icons.Default.Link, stringResource(R.string.ops_import_url), stringResource(R.string.ops_import_url_desc)) {
                    showUrlImport = true
                }
                ToolRow(Icons.Default.Inventory2, stringResource(R.string.ops_import_bundle), stringResource(R.string.ops_import_bundle_desc)) {
                    showBundleImport = true
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
                SectionTitle(stringResource(R.string.ops_dev_section))
                ToolRow(Icons.Default.ContentCopy, stringResource(R.string.ops_dev_prompt), stringResource(R.string.ops_dev_prompt_desc)) {
                    showDevPrompt = true
                }
                ToolRow(Icons.Default.AutoAwesome, stringResource(R.string.ops_ai_settings), stringResource(R.string.ops_ai_settings_value), onOpenAiSettings)
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    vm.result?.let { r -> ImportResultDialog(r, onDismiss = vm::dismissResult, onCopy = { copyToClipboard(context, it, copied) }) }
    pendingDelete?.let { p ->
        ConfirmDialog(
            title = stringResource(R.string.ops_delete_confirm, p.plugin.name),
            message = if (p.overridesBuiltin) stringResource(R.string.ops_delete_restores_builtin) else stringResource(R.string.ops_delete_message),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = { vm.delete(p.plugin.id); pendingDelete = null },
            onDismiss = { pendingDelete = null },
        )
    }
    if (showUrlImport) {
        ImportUrlDialog(
            onImport = { url -> showUrlImport = false; vm.importUrl(url) },
            onDismiss = { showUrlImport = false },
        )
    }
    if (showBundleImport) {
        ImportBundleDialog(
            onImportUrl = { url -> showBundleImport = false; vm.importBundleUrl(url) },
            onPickFile = {
                showBundleImport = false
                bundlePicker.launch(arrayOf("application/json", "text/plain", "*/*"))
            },
            onImportClipboard = {
                showBundleImport = false
                val text = readClipboard(context)
                if (text.isNullOrBlank()) copyToClipboardToast(context, emptyClipboard) else vm.importBundleText(text)
            },
            onDismiss = { showBundleImport = false },
        )
    }
    if (showDevPrompt) {
        DevPromptDialog(
            onCopy = { name, desc ->
                val prompt = PluginPackage.customizeDevPrompt(vm.repo.devPrompt, name, desc)
                copyToClipboard(context, prompt, copied)
                showDevPrompt = false
            },
            onDismiss = { showDevPrompt = false },
        )
    }
    inspecting?.let { p ->
        PluginDetailDialog(
            p = p,
            onExportJson = {
                vm.exportJson(p.plugin.id) { json ->
                    if (json != null) copyToClipboard(context, json, copied)
                    else copyToClipboardToast(context, exportFailed)
                }
            },
            onDismiss = { inspecting = null },
        )
    }
    if (showAudit) {
        val text = remember { vm.auditText() }
        AlertDialog(
            onDismissRequest = { showAudit = false },
            title = { Text(stringResource(R.string.ops_audit)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.ops_audit_desc), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    LogBlock(text.lines().ifEmpty { listOf(stringResource(R.string.ops_audit_empty)) }.take(200), 0)
                }
            },
            confirmButton = {
                TextButton(onClick = { copyToClipboard(context, text, copied) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.ops_audit_copy)) }
            },
            dismissButton = { TextButton(onClick = { showAudit = false }) { Text(stringResource(R.string.ops_close)) } },
        )
    }
}

private fun readClipboard(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}

private fun copyToClipboardToast(context: Context, text: String) {
    android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
}

@Composable
private fun PluginRow(
    p: InstalledPlugin,
    onClick: (() -> Unit)?,
    onDetails: () -> Unit,
    onReload: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val src = p.source
    Row(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(p.plugin.icon.ifBlank { "🧩" }, style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(p.plugin.name, style = MaterialTheme.typography.bodyLarge)
                Text(p.plugin.version, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Tag(
                    when {
                        src is PluginSource.Builtin -> stringResource(R.string.ops_builtin)
                        p.overridesBuiltin -> stringResource(R.string.ops_overrides)
                        else -> stringResource(R.string.ops_imported)
                    }
                )
            }
            if (p.plugin.description.isNotBlank()) {
                Text(p.plugin.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            p.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ops_details)) },
                    leadingIcon = { Icon(Icons.Default.Info, null) },
                    onClick = { menu = false; onDetails() },
                )
                if (src is PluginSource.Imported && (src.kind == PluginSource.FOLDER || src.kind == PluginSource.URL)) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (src.kind == PluginSource.URL) R.string.ops_reload_url else R.string.ops_reload
                                )
                            )
                        },
                        leadingIcon = { Icon(Icons.Default.Refresh, null) },
                        onClick = { menu = false; onReload() },
                    )
                }
                if (src is PluginSource.Imported) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete)) },
                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportUrlDialog(onImport: (String) -> Unit, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ops_import_url)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.ops_import_url_label)) },
                    placeholder = { Text("https://example.com/my-plugin.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.ops_import_url_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onImport(url) }, enabled = PluginPackage.normalizeUrl(url) != null) {
                Text(stringResource(R.string.ops_import_action))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun DevPromptDialog(onCopy: (serviceName: String, serviceDesc: String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ops_dev_prompt_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.ops_dev_prompt_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.ops_dev_service_name)) },
                    placeholder = { Text(stringResource(R.string.ops_dev_service_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text(stringResource(R.string.ops_dev_service_desc)) },
                    placeholder = { Text(stringResource(R.string.ops_dev_service_desc_hint)) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onCopy(name, desc) }) {
                Text(stringResource(R.string.ops_dev_prompt_copy))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PluginDetailDialog(p: InstalledPlugin, onExportJson: () -> Unit, onDismiss: () -> Unit) {
    val plugin = p.plugin
    val sourceText = when (val s = p.source) {
        is PluginSource.Builtin -> stringResource(R.string.ops_builtin)
        is PluginSource.Imported -> {
            val label = when (s.kind) {
                PluginSource.ZIP -> stringResource(R.string.ops_source_zip)
                PluginSource.FOLDER -> stringResource(R.string.ops_source_folder)
                PluginSource.TEXT -> stringResource(R.string.ops_source_text)
                PluginSource.URL -> stringResource(R.string.ops_source_url)
                PluginSource.BUNDLE -> stringResource(R.string.ops_source_bundle)
                else -> s.kind
            }
            if ((s.kind == PluginSource.URL || s.kind == PluginSource.BUNDLE) && !s.uri.isNullOrBlank()) "$label · ${s.uri}" else label
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${plugin.icon.ifBlank { "🧩" }} ${plugin.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.ops_detail_meta, plugin.id, plugin.version, plugin.shell),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                if (plugin.author.isNotBlank()) {
                    Text(stringResource(R.string.ops_detail_author, plugin.author), style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    stringResource(R.string.ops_detail_source, sourceText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (plugin.description.isNotBlank()) {
                    Text(plugin.description, style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(
                    stringResource(R.string.ops_detail_actions, plugin.actions.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                plugin.actions.forEach { a ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${a.label} (${a.id})", style = MaterialTheme.typography.bodySmall)
                            if (a.description.isNotBlank()) {
                                Text(a.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        RiskBadge(a.risk)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onExportJson) { Text(stringResource(R.string.ops_export_json)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ops_close)) } },
    )
}

@Composable
private fun Tag(text: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.extraSmall) {
        Text(text, Modifier.padding(horizontal = 5.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ToolRow(icon: ImageVector, title: String, desc: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ImportBundleDialog(
    onImportUrl: (String) -> Unit,
    onPickFile: () -> Unit,
    onImportClipboard: () -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ops_import_bundle_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.ops_import_bundle_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.ops_import_bundle_url_label)) },
                    placeholder = { Text("https://ops.example.com/plugins-bundle.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onPickFile) { Text(stringResource(R.string.ops_import_bundle_pick_file)) }
                    TextButton(onClick = onImportClipboard) { Text(stringResource(R.string.ops_import_bundle_clipboard)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onImportUrl(url) }, enabled = PluginPackage.normalizeUrl(url) != null) {
                Text(stringResource(R.string.ops_import_action))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ImportResultDialog(r: ImportResult, onDismiss: () -> Unit, onCopy: (String) -> Unit) {
    val (title, body) = when (r) {
        is ImportResult.Ok -> stringResource(R.string.ops_import_ok_title) to buildString {
            append(
                if (r.replacedVersion != null) stringResource(R.string.ops_import_upgraded, r.plugin.name, r.replacedVersion, r.plugin.version)
                else stringResource(R.string.ops_import_ok, r.plugin.name, r.plugin.version)
            )
            if (r.skipped.isNotEmpty()) append("\n\n").append(stringResource(R.string.ops_skipped, r.skipped.joinToString("\n")))
        }
        is ImportResult.Bundle -> {
            val t = if (r.summary.failedCount > 0) stringResource(R.string.ops_import_bundle_partial_title)
            else stringResource(R.string.ops_import_bundle_ok_title)
            t to r.summary.formatReport()
        }
        is ImportResult.Invalid -> stringResource(R.string.ops_import_invalid) to PluginParser.formatIssues(r.issues)
        is ImportResult.Failed -> stringResource(R.string.ops_import_failed) to r.message
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = if (r is ImportResult.Invalid || r is ImportResult.Bundle) FontFamily.Monospace else null,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
        dismissButton = when (r) {
            is ImportResult.Ok -> null
            is ImportResult.Bundle -> ({ TextButton(onClick = { onCopy(body) }) { Text(stringResource(R.string.ops_copy_summary)) } })
            else -> ({ TextButton(onClick = { onCopy(body) }) { Text(stringResource(R.string.ops_copy_issues)) } })
        },
    )
}
