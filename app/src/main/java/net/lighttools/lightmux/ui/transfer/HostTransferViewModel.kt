package net.lighttools.lightmux.ui.transfer

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import net.lighttools.lightmux.data.BackupParseError
import net.lighttools.lightmux.data.BackupParseException
import net.lighttools.lightmux.data.Host
import net.lighttools.lightmux.data.HostBackup
import net.lighttools.lightmux.data.HostBackupBundle
import net.lighttools.lightmux.data.HostBackupFile
import net.lighttools.lightmux.data.HostStore
import net.lighttools.lightmux.data.SshKey
import net.lighttools.lightmux.data.SshKeyStore

/** 导入/导出操作的结果反馈。 */
sealed interface TransferStatus {
    data class Exported(val hostCount: Int, val includeCredentials: Boolean) : TransferStatus
    data object ExportFailed : TransferStatus
    data class Imported(
        val imported: Int,
        val overwritten: Int,
        val skipped: Int,
        val keysAdded: Int,
    ) : TransferStatus

    data class ImportFailed(val error: BackupParseError) : TransferStatus
}

class HostTransferViewModel(
    private val hostStore: HostStore,
    private val keyStore: SshKeyStore,
) : ViewModel() {

    var hosts by mutableStateOf<List<Host>>(emptyList())
        private set

    var keys by mutableStateOf<List<SshKey>>(emptyList())
        private set

    var selectedIds by mutableStateOf<Set<String>>(emptySet())
        private set

    /** 默认开启：另一台手机导入后直接可用是主场景；用户可随时关掉只导结构。 */
    var includeCredentials by mutableStateOf(true)
        private set

    var pendingImport by mutableStateOf<HostBackupBundle?>(null)
        private set

    var overwriteExisting by mutableStateOf(false)
        private set

    var busy by mutableStateOf(false)
        private set

    var status by mutableStateOf<TransferStatus?>(null)
        private set

    private var selectionInitialized = false

    val allSelected: Boolean
        get() = hosts.isNotEmpty() && selectedIds.size == hosts.size

    val missingJumps: Map<String, Host>
        get() = HostBackup.missingJumpHosts(selectedIds, hosts)

    val conflictingIds: Set<String>
        get() = pendingImport?.let { HostBackup.conflictingHostIds(it, hosts) }.orEmpty()

    init {
        viewModelScope.launch {
            hostStore.hosts.collect { list ->
                val prevAllSelected = !selectionInitialized || (hosts.isNotEmpty() && selectedIds.size == hosts.size)
                hosts = list
                if (list.isNotEmpty()) {
                    selectionInitialized = true
                    val validIds = list.mapTo(HashSet()) { it.id }
                    selectedIds = if (prevAllSelected) validIds else selectedIds.intersect(validIds)
                } else {
                    selectedIds = emptySet()
                }
            }
        }
        viewModelScope.launch {
            keyStore.keys.collect { keys = it }
        }
    }

    fun toggleHost(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun toggleSelectAll() {
        selectedIds = if (allSelected) emptySet() else hosts.mapTo(HashSet()) { it.id }
    }

    fun onIncludeCredentialsChange(include: Boolean) {
        includeCredentials = include
    }

    fun onOverwriteExistingChange(overwrite: Boolean) {
        overwriteExisting = overwrite
    }

    fun clearStatus() {
        status = null
    }

    fun dismissImport() {
        pendingImport = null
        overwriteExisting = false
    }

    fun exportTo(resolver: ContentResolver, uri: Uri) {
        if (busy || selectedIds.isEmpty()) return
        busy = true
        val bundle = HostBackup.buildExport(
            hosts = hosts,
            selectedIds = selectedIds,
            allKeys = keys,
            includeCredentials = includeCredentials,
        )
        viewModelScope.launch {
            val result = HostBackupFile.write(resolver, uri, bundle)
            busy = false
            status = if (result.isSuccess) {
                TransferStatus.Exported(bundle.hosts.size, bundle.includeCredentials)
            } else {
                TransferStatus.ExportFailed
            }
        }
    }

    fun loadImportFrom(resolver: ContentResolver, uri: Uri) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            val result = HostBackupFile.read(resolver, uri)
            busy = false
            result.onSuccess { bundle ->
                status = null
                overwriteExisting = false
                pendingImport = bundle
            }.onFailure { err ->
                val code = (err as? BackupParseException)?.error ?: BackupParseError.Unreadable
                status = TransferStatus.ImportFailed(code)
            }
        }
    }

    fun confirmImport() {
        val bundle = pendingImport ?: return
        if (busy) return
        busy = true
        val plan = HostBackup.planImport(
            bundle = bundle,
            existingHosts = hosts,
            existingKeys = keys,
            overwriteExisting = overwriteExisting,
        )
        viewModelScope.launch {
            // 先写密钥再写主机：HostStore 读取时会按 keyId 装配私钥，顺序反了会短暂闪烁「凭据丢失」。
            keyStore.upsertAll(plan.keysToUpsert)
            hostStore.upsertAll(plan.hostsToUpsert)
            busy = false
            pendingImport = null
            overwriteExisting = false
            status = TransferStatus.Imported(
                imported = plan.importedCount,
                overwritten = plan.overwrittenCount,
                skipped = plan.skippedCount,
                keysAdded = plan.keysAddedCount,
            )
        }
    }
}
