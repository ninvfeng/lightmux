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
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
    fun reimport(id: String) = run { repo.reimport(id) }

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
    onOpenAiSettings: () -> Unit,
) {
    val context = LocalContext.current
    val installed by vm.repo.installed.collectAsState()
    val broken by vm.repo.broken.collectAsState()
    val copied = stringResource(R.string.ops_copied)
    var pendingDelete by remember { mutableStateOf<InstalledPlugin?>(null) }
    var showAudit by remember { mutableStateOf(false) }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importZip) }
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
            items(installed, key = { it.plugin.id }) { p ->
                PluginRow(
                    p = p,
                    onClick = onOpenPlugin?.let { open -> { open(p.plugin.id) } },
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
                HorizontalDivider(Modifier.padding(top = 8.dp))
                SectionTitle(stringResource(R.string.ops_dev_section))
                ToolRow(Icons.Default.ContentCopy, stringResource(R.string.ops_dev_prompt), stringResource(R.string.ops_dev_prompt_desc)) {
                    copyToClipboard(context, vm.repo.devPrompt, copied)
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
private fun PluginRow(p: InstalledPlugin, onClick: (() -> Unit)?, onReload: () -> Unit, onDelete: () -> Unit) {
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
        if (src is PluginSource.Imported) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (src.kind == PluginSource.FOLDER) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ops_reload)) },
                            leadingIcon = { Icon(Icons.Default.Refresh, null) },
                            onClick = { menu = false; onReload() },
                        )
                    }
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
private fun ImportResultDialog(r: ImportResult, onDismiss: () -> Unit, onCopy: (String) -> Unit) {
    val (title, body) = when (r) {
        is ImportResult.Ok -> stringResource(R.string.ops_import_ok_title) to buildString {
            append(
                if (r.replacedVersion != null) stringResource(R.string.ops_import_upgraded, r.plugin.name, r.replacedVersion, r.plugin.version)
                else stringResource(R.string.ops_import_ok, r.plugin.name, r.plugin.version)
            )
            if (r.skipped.isNotEmpty()) append("\n\n").append(stringResource(R.string.ops_skipped, r.skipped.joinToString("\n")))
        }
        is ImportResult.Invalid -> stringResource(R.string.ops_import_invalid) to r.issues.joinToString("\n") { "• ${it.path}：${it.message}" }
        is ImportResult.Failed -> stringResource(R.string.ops_import_failed) to r.message
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(body, style = MaterialTheme.typography.bodyMedium, fontFamily = if (r is ImportResult.Invalid) FontFamily.Monospace else null)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
        dismissButton = if (r !is ImportResult.Ok) ({
            TextButton(onClick = { onCopy(body) }) { Text(stringResource(R.string.ops_copy_issues)) }
        }) else null,
    )
}
