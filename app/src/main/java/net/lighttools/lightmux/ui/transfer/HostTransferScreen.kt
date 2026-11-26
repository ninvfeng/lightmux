package net.lighttools.lightmux.ui.transfer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.lighttools.lightmux.R
import net.lighttools.lightmux.data.AuthMethod
import net.lighttools.lightmux.data.BackupParseError
import net.lighttools.lightmux.data.ExportHost
import net.lighttools.lightmux.data.Host
import net.lighttools.lightmux.data.HostBackupBundle
import net.lighttools.lightmux.data.HostBackupFile
import net.lighttools.lightmux.data.StoreCodec
import net.lighttools.lightmux.ui.common.BackButton
import net.lighttools.lightmux.ui.common.ErrorBanner

/**
 * 主机配置导入与导出页。
 *
 * 返回走中央栈，页面内部不写 BackHandler（CLAUDE.md 架构要点 ④）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostTransferScreen(
    vm: HostTransferViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resolver = LocalContext.current.contentResolver

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        uri?.let { vm.exportTo(resolver, it) }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let { vm.loadImportFrom(resolver, it) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.transfer_title)) },
                navigationIcon = { BackButton(onBack) },
            )
        },
        bottomBar = {
            if (vm.hosts.isNotEmpty()) {
                Surface(tonalElevation = 2.dp) {
                    Button(
                        onClick = { exportLauncher.launch(HostBackupFile.DEFAULT_FILE_NAME) },
                        enabled = !vm.busy && vm.selectedIds.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Icon(Icons.Outlined.Upload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.transfer_export_action, vm.selectedIds.size))
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            vm.status?.let { st ->
                StatusBanner(status = st, onDismiss = vm::clearStatus)
            }

            LazyColumn(modifier = Modifier.fillMaxSize()) {
                item(key = "import_section") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.transfer_section_import),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.transfer_import_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = {
                                importLauncher.launch(
                                    arrayOf("application/json", "text/plain", "*/*"),
                                )
                            },
                            enabled = !vm.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Download, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.transfer_import_pick))
                        }
                    }
                    HorizontalDivider()
                }

                item(key = "export_header") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.transfer_section_export),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            if (vm.hosts.isNotEmpty()) {
                                TextButton(onClick = vm::toggleSelectAll) {
                                    Text(
                                        stringResource(
                                            if (vm.allSelected) R.string.transfer_deselect_all
                                            else R.string.transfer_select_all,
                                        )
                                    )
                                }
                            }
                        }

                        if (vm.hosts.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { vm.onIncludeCredentialsChange(!vm.includeCredentials) }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.transfer_include_credentials),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        text = stringResource(
                                            if (vm.includeCredentials) R.string.transfer_include_credentials_on
                                            else R.string.transfer_include_credentials_off,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (vm.includeCredentials) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                Switch(
                                    checked = vm.includeCredentials,
                                    onCheckedChange = vm::onIncludeCredentialsChange,
                                )
                            }
                            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }

                if (vm.hosts.isEmpty()) {
                    item(key = "export_empty") {
                        Text(
                            text = stringResource(R.string.transfer_export_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    val missingJumps = vm.missingJumps
                    items(vm.hosts, key = { it.id }) { host ->
                        ExportHostRow(
                            host = host,
                            selected = host.id in vm.selectedIds,
                            missingJump = missingJumps[host.id],
                            onToggle = { vm.toggleHost(host.id) },
                        )
                    }
                }
            }
        }
    }

    vm.pendingImport?.let { bundle ->
        ImportPreviewDialog(
            bundle = bundle,
            conflictingIds = vm.conflictingIds,
            overwriteExisting = vm.overwriteExisting,
            onOverwriteChange = vm::onOverwriteExistingChange,
            onConfirm = vm::confirmImport,
            onDismiss = vm::dismissImport,
        )
    }
}

@Composable
private fun ExportHostRow(
    host: Host,
    selected: Boolean,
    missingJump: Host?,
    onToggle: () -> Unit,
) {
    val authLabel = when (host.auth) {
        is AuthMethod.PrivateKey -> stringResource(R.string.auth_key)
        is AuthMethod.Password -> stringResource(R.string.auth_password)
        AuthMethod.None -> stringResource(R.string.auth_none)
        AuthMethod.Agent -> "ssh-agent"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = { onToggle() })
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = host.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${host.endpoint} · $authLabel",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (missingJump != null) {
                Text(
                    text = stringResource(R.string.transfer_missing_jump_hint, missingJump.name),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun StatusBanner(status: TransferStatus, onDismiss: () -> Unit) {
    when (status) {
        is TransferStatus.ExportFailed -> ErrorBanner(
            message = stringResource(R.string.transfer_export_failed),
            actionLabel = stringResource(R.string.close),
            onAction = onDismiss,
        )

        is TransferStatus.ImportFailed -> ErrorBanner(
            message = stringResource(
                when (status.error) {
                    BackupParseError.Unreadable -> R.string.transfer_error_unreadable
                    BackupParseError.InvalidFormat -> R.string.transfer_error_invalid
                    BackupParseError.UnsupportedVersion -> R.string.transfer_error_version
                    BackupParseError.Empty -> R.string.transfer_error_empty
                }
            ),
            actionLabel = stringResource(R.string.close),
            onAction = onDismiss,
        )

        is TransferStatus.Exported -> SuccessBanner(
            message = stringResource(
                if (status.includeCredentials) R.string.transfer_exported_with_creds
                else R.string.transfer_exported_no_creds,
                status.hostCount,
            ),
            onDismiss = onDismiss,
        )

        is TransferStatus.Imported -> {
            val totalWritten = status.imported + status.overwritten
            val message = when {
                totalWritten == 0 && status.skipped > 0 ->
                    stringResource(R.string.transfer_imported_all_skipped, status.skipped)

                status.skipped > 0 && status.keysAdded > 0 ->
                    stringResource(
                        R.string.transfer_imported_full,
                        totalWritten,
                        status.keysAdded,
                        status.skipped,
                    )

                status.keysAdded > 0 ->
                    stringResource(R.string.transfer_imported_with_keys, totalWritten, status.keysAdded)

                status.skipped > 0 ->
                    stringResource(R.string.transfer_imported_with_skipped, totalWritten, status.skipped)

                else ->
                    stringResource(R.string.transfer_imported_simple, totalWritten)
            }
            SuccessBanner(message = message, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun SuccessBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        }
    }
}

@Composable
private fun ImportPreviewDialog(
    bundle: HostBackupBundle,
    conflictingIds: Set<String>,
    overwriteExisting: Boolean,
    onOverwriteChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.transfer_import_preview_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (bundle.includeCredentials) {
                        if (bundle.keys.isNotEmpty()) {
                            stringResource(
                                R.string.transfer_import_summary_with_keys,
                                bundle.hosts.size,
                                bundle.keys.size,
                            )
                        } else {
                            stringResource(R.string.transfer_import_summary_with_creds, bundle.hosts.size)
                        }
                    } else {
                        stringResource(R.string.transfer_import_summary_no_creds, bundle.hosts.size)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    bundle.hosts.forEach { host ->
                        ImportPreviewHostItem(host = host, exists = host.id in conflictingIds)
                    }
                }

                if (conflictingIds.isNotEmpty()) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOverwriteChange(!overwriteExisting) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = overwriteExisting, onCheckedChange = onOverwriteChange)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.transfer_overwrite_existing, conflictingIds.size),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.transfer_import_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun ImportPreviewHostItem(host: ExportHost, exists: Boolean) {
    val authLabel = when (host.auth.type) {
        StoreCodec.TYPE_KEY -> stringResource(R.string.auth_key)
        StoreCodec.TYPE_NONE -> stringResource(R.string.auth_none)
        StoreCodec.TYPE_AGENT -> "ssh-agent"
        else -> stringResource(R.string.auth_password)
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = host.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (exists) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.transfer_host_exists_tag),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(
            text = "${host.username}@${host.hostname}:${host.port} · $authLabel",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
    }
}
