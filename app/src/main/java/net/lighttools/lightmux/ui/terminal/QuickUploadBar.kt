package net.lighttools.lightmux.ui.terminal

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.lighttools.lightmux.R
import net.lighttools.lightmux.session.TermSessionHandle
import net.lighttools.lightmux.sftp.LocalSource
import net.lighttools.lightmux.sftp.QuickUpload
import net.lighttools.lightmux.sftp.SftpPath
import net.lighttools.lightmux.sftp.SftpRepository
import net.lighttools.lightmux.sftp.TransferCancelledException
import net.lighttools.lightmux.sftp.queryDisplayName
import net.lighttools.lightmux.sftp.queryFileSize
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 终端快捷上传条的状态。 */
sealed interface QuickUploadUiState {
    data object Idle : QuickUploadUiState

    data object NotConnected : QuickUploadUiState

    data class Uploading(
        val index: Int,
        val total: Int,
        val currentName: String,
        val transferredBytes: Long,
        val totalBytes: Long,
    ) : QuickUploadUiState

    data class Succeeded(
        val count: Int,
        val singlePath: String?,
    ) : QuickUploadUiState

    data class Partial(
        val succeededCount: Int,
        val failedCount: Int,
        val error: String,
    ) : QuickUploadUiState

    data class Failed(val error: String) : QuickUploadUiState

    data object Cancelled : QuickUploadUiState
}

/**
 * 终端快捷上传的状态与调度。
 *
 * 按会话 id 挂在 Activity 的 ViewModelStore 上：转屏或短暂切去别的页面时不会打断正在进行的上传，
 * 上传完成后的待粘贴文本也不会串到别的会话里。
 */
class QuickUploadViewModel(
    private val sftpRepository: SftpRepository,
    private val resolver: ContentResolver,
) : ViewModel() {

    var uiState by mutableStateOf<QuickUploadUiState>(QuickUploadUiState.Idle)
        private set

    /** 上传成功后等待粘贴进当前终端命令行的转义路径文本；消费后置空。 */
    var pendingPaste by mutableStateOf<String?>(null)
        private set

    private var job: Job? = null
    private var cancelled = AtomicBoolean(false)
    private var runId = 0L
    private val activeStream = AtomicReference<Closeable?>(null)

    val isUploading: Boolean
        get() = uiState is QuickUploadUiState.Uploading

    fun reportNotConnected() {
        if (isUploading) return
        uiState = QuickUploadUiState.NotConnected
    }

    fun consumePendingPaste() {
        pendingPaste = null
    }

    fun dismiss() {
        if (!isUploading) uiState = QuickUploadUiState.Idle
    }

    fun cancel() {
        if (!isUploading) return
        cancelled.set(true)
        runCatching { activeStream.getAndSet(null)?.close() }
        job?.cancel()
        uiState = QuickUploadUiState.Cancelled
    }

    fun upload(handle: TermSessionHandle, uris: List<Uri>) {
        if (uris.isEmpty() || isUploading) return
        val connection = handle.connection
        if (!connection.isConnected) {
            uiState = QuickUploadUiState.NotConnected
            return
        }

        val cancelFlag = AtomicBoolean(false)
        cancelled = cancelFlag
        val currentRunId = ++runId
        var lastProgressAt = 0L

        job?.cancel()
        uiState = QuickUploadUiState.Uploading(
            index = 0,
            total = uris.size,
            currentName = "",
            transferredBytes = 0L,
            totalBytes = 0L,
        )

        job = viewModelScope.launch {
            try {
                // 先在 IO 线程读取 SAF 元数据，避免多选时跨进程 binder 阻塞主线程
                val sources = withContext(Dispatchers.IO) {
                    uris.mapIndexed { idx, uri ->
                        val rawName = resolver.queryDisplayName(uri)
                        val size = resolver.queryFileSize(uri)
                        val fallback = if (uris.size > 1) "upload-${System.currentTimeMillis()}-${idx + 1}"
                        else "upload-${System.currentTimeMillis()}"
                        object : LocalSource {
                            override val name: String = rawName ?: fallback
                            override val length: Long = size
                            override fun open(): InputStream = resolver.openInputStream(uri)
                                ?.also { activeStream.set(it) }
                                ?: throw IOException("cannot open $uri")
                        }
                    }
                }
                if (cancelFlag.get()) throw TransferCancelledException()

                val result = sftpRepository.quickUpload(
                    connection = connection,
                    items = sources,
                    remoteDir = QuickUpload.REMOTE_DIR,
                    isCancelled = { cancelFlag.get() },
                    onFileStart = { index, total, remoteName, totalBytes ->
                        lastProgressAt = 0L
                        viewModelScope.launch(Dispatchers.Main.immediate) {
                            if (!cancelFlag.get() && runId == currentRunId && isUploading) {
                                uiState = QuickUploadUiState.Uploading(
                                    index = index + 1,
                                    total = total,
                                    currentName = remoteName,
                                    transferredBytes = 0L,
                                    totalBytes = totalBytes,
                                )
                            }
                        }
                    },
                    onFileProgress = { index, total, remoteName, transferred, totalBytes ->
                        val now = System.currentTimeMillis()
                        if (now - lastProgressAt >= PROGRESS_INTERVAL_MS) {
                            lastProgressAt = now
                            viewModelScope.launch(Dispatchers.Main.immediate) {
                                if (!cancelFlag.get() && runId == currentRunId && isUploading) {
                                    uiState = QuickUploadUiState.Uploading(
                                        index = index + 1,
                                        total = total,
                                        currentName = remoteName,
                                        transferredBytes = transferred,
                                        totalBytes = totalBytes,
                                    )
                                }
                            }
                        }
                    },
                )

                if (cancelFlag.get()) {
                    uiState = QuickUploadUiState.Cancelled
                    return@launch
                }

                if (result.uploadedPaths.isEmpty()) {
                    val first = result.failures.firstOrNull()
                    uiState = QuickUploadUiState.Failed(first?.error ?: "Upload failed")
                    return@launch
                }

                pendingPaste = QuickUpload.formatPasteText(result.uploadedPaths)
                uiState = if (result.failures.isEmpty()) {
                    QuickUploadUiState.Succeeded(
                        count = result.uploadedPaths.size,
                        singlePath = result.uploadedPaths.singleOrNull(),
                    )
                } else {
                    val first = result.failures.first()
                    QuickUploadUiState.Partial(
                        succeededCount = result.uploadedPaths.size,
                        failedCount = result.failures.size,
                        error = "${first.name}: ${first.error}",
                    )
                }
            } catch (e: TransferCancelledException) {
                uiState = QuickUploadUiState.Cancelled
            } catch (e: CancellationException) {
                if (cancelFlag.get()) uiState = QuickUploadUiState.Cancelled
                throw e
            } catch (e: Exception) {
                uiState = if (cancelFlag.get()) {
                    QuickUploadUiState.Cancelled
                } else {
                    QuickUploadUiState.Failed(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
                }
            } finally {
                runCatching { activeStream.getAndSet(null)?.close() }
                job = null
            }
        }
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 200L
    }
}

/** 贴在快捷栏上方的轻量上传状态条；空闲时不占高度。 */
@Composable
fun QuickUploadBar(
    vm: QuickUploadViewModel,
    modifier: Modifier = Modifier,
) {
    val state = vm.uiState
    if (state == QuickUploadUiState.Idle) return

    LaunchedEffect(state) {
        when (state) {
            is QuickUploadUiState.Succeeded -> {
                delay(SUCCESS_DISMISS_MS)
                vm.dismiss()
            }

            QuickUploadUiState.Cancelled -> {
                delay(CANCELLED_DISMISS_MS)
                vm.dismiss()
            }

            else -> Unit
        }
    }

    val isError = state is QuickUploadUiState.Failed ||
        state is QuickUploadUiState.Partial ||
        state is QuickUploadUiState.NotConnected

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (isError) MaterialTheme.colorScheme.errorContainer
        else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer
        else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val icon = when {
                    isError -> Icons.Filled.ErrorOutline
                    state is QuickUploadUiState.Succeeded -> Icons.Filled.CheckCircle
                    else -> Icons.Filled.UploadFile
                }
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = statusText(state),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (isError) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state is QuickUploadUiState.Uploading) {
                    TextButton(onClick = vm::cancel) { Text(stringResource(R.string.cancel)) }
                } else {
                    IconButton(onClick = vm::dismiss) {
                        Icon(Icons.Filled.Close, stringResource(R.string.close))
                    }
                }
            }
            if (state is QuickUploadUiState.Uploading) {
                if (state.totalBytes > 0L) {
                    val progress = (state.transferredBytes.toDouble() / state.totalBytes)
                        .toFloat()
                        .coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun statusText(state: QuickUploadUiState): String = when (state) {
    QuickUploadUiState.Idle -> ""
    QuickUploadUiState.NotConnected -> stringResource(R.string.quick_upload_not_connected)
    QuickUploadUiState.Cancelled -> stringResource(R.string.quick_upload_cancelled)
    is QuickUploadUiState.Uploading -> {
        if (state.currentName.isEmpty()) {
            stringResource(R.string.quick_upload_preparing)
        } else {
            val progressText = if (state.totalBytes > 0L) {
                stringResource(
                    R.string.files_transfer_progress,
                    SftpPath.humanSize(state.transferredBytes),
                    SftpPath.humanSize(state.totalBytes),
                )
            } else {
                stringResource(
                    R.string.files_transfer_unknown_progress,
                    SftpPath.humanSize(state.transferredBytes),
                )
            }
            if (state.total > 1) {
                stringResource(
                    R.string.quick_upload_progress_multi,
                    state.index,
                    state.total,
                    state.currentName,
                    progressText,
                )
            } else {
                stringResource(R.string.quick_upload_progress_single, state.currentName, progressText)
            }
        }
    }

    is QuickUploadUiState.Succeeded -> if (state.count == 1 && state.singlePath != null) {
        stringResource(R.string.quick_upload_done_single, state.singlePath)
    } else {
        stringResource(R.string.quick_upload_done_multi, state.count)
    }

    is QuickUploadUiState.Partial -> stringResource(
        R.string.quick_upload_partial,
        state.succeededCount,
        state.failedCount,
        state.error,
    )

    is QuickUploadUiState.Failed -> stringResource(R.string.quick_upload_failed, state.error)
}

private const val SUCCESS_DISMISS_MS = 3_500L
private const val CANCELLED_DISMISS_MS = 2_000L
