package moe.ouom.neriplayer.ui.component.lyrics

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.toEnhancedLrcText
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar

private const val StagedLrcDirName = "lyric_lrc_export"
private const val StagedLrcMaxAgeMs = 24 * 60 * 60 * 1000L

/** 最后修改时间比打开选择器早出这么多才算旧文件，网盘和手机的钟不会完全一样 */
private const val PickedFileClockSlackMs = 5 * 60 * 1000L
private val SafeRequestIdPattern = Regex("^[0-9a-fA-F-]+$")
internal val LrcUnsafeNameCharacters = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

internal val LocalLyricLrcExporter = staticCompositionLocalOf<LyricLrcExporter?> { null }

internal data class LyricLrcWriteResult(
    val id: Long,
    val messageRes: Int,
    val succeeded: Boolean,
    val onSuccess: (() -> Unit)?,
    val messageArg: String? = null
) {
    fun message(resources: Resources): String =
        if (messageArg == null) resources.getString(messageRes) else resources.getString(messageRes, messageArg)
}

/** 要写进文件的歌词，[stagedAt] 是准备好、马上要打开选择器的时间 */
internal class LyricLrcPayload(val text: String, val stagedAt: Long)

internal enum class LyricLrcSaveOutcome {
    Saved,
    Failed,

    /** 留不下原来的内容，所以没有动那个文件 */
    NotOverwritten,

    /** 文件写坏了，原来的内容也没能放回去 */
    OriginalNotPutBack
}

internal data class LyricLrcOwnerWriteState(
    val writing: Boolean = false,
    val result: LyricLrcWriteResult? = null
)

/**
 * Stages pending export payloads in a cache file, outside saved-instance Bundles, before the picker
 * is launched and runs SAF writes independently of Activity lifecycles.
 */
internal class LyricLrcExportWriteCoordinator(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val writer: suspend (Context, Uri, LyricLrcPayload) -> LyricLrcSaveOutcome = { context, uri, payload ->
        saveLyricLrc(context, uri, payload)
    }
) {
    private val nextResultId = AtomicLong(0L)
    private val states = MutableStateFlow<Map<String, LyricLrcOwnerWriteState>>(emptyMap())

    fun stateFlow(): StateFlow<Map<String, LyricLrcOwnerWriteState>> = states

    fun isWriting(ownerId: String): Boolean = states.value[ownerId]?.writing == true

    suspend fun stagePayload(requestId: String, appContext: Context, content: String): Boolean {
        var staged = false
        try {
            staged = withContext(NonCancellable + Dispatchers.IO) { writeStagedLrcFile(appContext, requestId, content) }
        } finally {
            // 写的时候页面关了，切回来这一步就会抛出取消异常，之后没有人会再来取这份文件
            if (!staged) discardStaged(requestId, appContext)
        }
        return staged
    }

    fun discardStaged(requestId: String, appContext: Context) {
        scope.launch { deleteStagedLrcFile(appContext, requestId) }
    }

    fun consumeResult(ownerId: String, resultId: Long): LyricLrcWriteResult? {
        var consumed: LyricLrcWriteResult? = null
        states.update { current ->
            val ownerState = current[ownerId] ?: return@update current
            val pending = ownerState.result?.takeIf { it.id == resultId } ?: return@update current
            consumed = pending
            val updated = ownerState.copy(result = null)
            if (updated.writing) current + (ownerId to updated) else current - ownerId
        }
        return consumed
    }

    fun startWrite(
        ownerId: String,
        requestId: String,
        appContext: Context,
        uri: Uri,
        onSuccess: (() -> Unit)?
    ) {
        states.update { current ->
            current + (ownerId to LyricLrcOwnerWriteState(writing = true, result = null))
        }
        scope.launch {
            var outcome = LyricLrcSaveOutcome.Failed
            try {
                val payload = readStagedLrcFile(appContext, requestId)
                if (payload != null) {
                    outcome = writer(appContext, uri, payload)
                } else if (lrcDocument(appContext, uri).size == 0L) {
                    deleteDocument(appContext, uri)
                }
            } finally {
                deleteStagedLrcFile(appContext, requestId)
                val event = writeResult(outcome, LyricLrcOriginals.saveWaiting(appContext), onSuccess)
                states.update { current ->
                    val pruned = if (current.size >= 8) current.filterValues { it.writing } else current
                    pruned + (ownerId to LyricLrcOwnerWriteState(writing = false, result = event))
                }
            }
        }
    }

    /** 原来的文件要是没能放回去，用户得知道它现在在哪里 */
    private fun writeResult(
        outcome: LyricLrcSaveOutcome,
        savedOriginals: List<String>,
        onSuccess: (() -> Unit)?
    ): LyricLrcWriteResult {
        val savedTo = savedOriginals.takeIf { outcome == LyricLrcSaveOutcome.OriginalNotPutBack && it.isNotEmpty() }
        return LyricLrcWriteResult(
            id = nextResultId.incrementAndGet(),
            messageRes = when (outcome) {
                LyricLrcSaveOutcome.Saved -> CoreCommonR.string.lyric_export_success
                LyricLrcSaveOutcome.Failed -> CoreCommonR.string.lyric_export_failed
                LyricLrcSaveOutcome.NotOverwritten -> CoreCommonR.string.lyric_export_not_overwritten
                LyricLrcSaveOutcome.OriginalNotPutBack ->
                    if (savedTo == null) CoreCommonR.string.lyric_export_original_kept
                    else CoreCommonR.string.lyric_export_original_saved
            },
            succeeded = outcome == LyricLrcSaveOutcome.Saved,
            onSuccess = onSuccess,
            messageArg = savedTo?.joinToString("\n")
        )
    }
}

internal val DefaultLyricLrcExportWriteCoordinator = LyricLrcExportWriteCoordinator()

/**
 * Owns the SAF document-creation launcher outside conditional share sheets so export completion
 * survives song switches and host Activity recreation without storing large lyrics in Bundles.
 */
@Stable
class LyricLrcExporter internal constructor(
    private val exportingState: State<Boolean>,
    internal val overrideMessageSink: MutableState<((String) -> Unit)?>,
    private val onExport: (song: SongItem, lyrics: List<LyricEntry>, offsetMs: Long, onSuccess: () -> Unit) -> Unit
) {
    val isExporting: Boolean
        get() = exportingState.value

    fun export(
        song: SongItem,
        lyrics: List<LyricEntry>,
        offsetMs: Long,
        onSuccess: () -> Unit = {}
    ) = onExport(song, lyrics, offsetMs, onSuccess)
}

@Composable
fun rememberLyricLrcExporter(
    onShowMessage: (String) -> Unit
): LyricLrcExporter = rememberLyricLrcExporter(onShowMessage, DefaultLyricLrcExportWriteCoordinator)

@Composable
internal fun rememberSnackbarLyricLrcExporter(
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope
): LyricLrcExporter = rememberLyricLrcExporter { message ->
    scope.launch { snackbarHostState.showNeriSnackbar(message) }
}

@Composable
internal fun rememberLyricLrcExporter(
    onShowMessage: (String) -> Unit,
    writeCoordinator: LyricLrcExportWriteCoordinator
): LyricLrcExporter {
    val context = LocalContext.current
    val currentResources by rememberUpdatedState(LocalResources.current)
    val appContext = remember(context) { context.applicationContext }
    val scope = rememberCoroutineScope()
    val currentShowMessage by rememberUpdatedState(onShowMessage)
    val overrideMessageSink = remember { mutableStateOf<((String) -> Unit)?>(null) }
    val ownerId = rememberSaveable { UUID.randomUUID().toString() }
    val stagingState = remember { mutableStateOf(false) }
    // Keep only a small request ID in saved state to avoid TransactionTooLargeException on long YRC.
    val pendingRequestId = rememberSaveable { mutableStateOf<String?>(null) }
    var pendingOnSuccess by remember { mutableStateOf<(() -> Unit)?>(null) }
    val allWriteStates = writeCoordinator.stateFlow().collectAsState()
    val completedResult = allWriteStates.value[ownerId]?.result
    LaunchedEffect(ownerId, completedResult?.id) {
        val resultId = completedResult?.id ?: return@LaunchedEffect
        val event = writeCoordinator.consumeResult(ownerId, resultId) ?: return@LaunchedEffect
        val message = event.message(currentResources)
        if (event.succeeded) {
            (overrideMessageSink.value ?: currentShowMessage)(message)
            event.onSuccess?.invoke()
        } else {
            // 失败后分享弹窗还开着，会挡住页面底部的提示
            AppFeedback.showToast(appContext, message, SnackbarDuration.Long)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val requestId = pendingRequestId.value
        val onSuccess = pendingOnSuccess
        pendingRequestId.value = null
        pendingOnSuccess = null
        if (requestId == null) return@rememberLauncherForActivityResult
        if (uri == null) {
            writeCoordinator.discardStaged(requestId, appContext)
        } else {
            writeCoordinator.startWrite(ownerId, requestId, appContext, uri, onSuccess)
        }
    }
    val exportingState = remember(ownerId, writeCoordinator) {
        derivedStateOf {
            stagingState.value || pendingRequestId.value != null || allWriteStates.value[ownerId]?.writing == true
        }
    }
    val currentPicker by rememberUpdatedState(picker)
    return remember(ownerId, writeCoordinator) {
        LyricLrcExporter(exportingState, overrideMessageSink) { song, lyrics, offsetMs, onSuccess ->
            if (stagingState.value || pendingRequestId.value != null || writeCoordinator.isWriting(ownerId)) {
                return@LyricLrcExporter
            }
            stagingState.value = true
            val requestId = UUID.randomUUID().toString()
            val fileName = lyricLrcFileName(song)
            scope.launch {
                val staged = try {
                    val content = withContext(Dispatchers.Default) { lyrics.toEnhancedLrcText(offsetMs) }
                    writeCoordinator.stagePayload(requestId, appContext, content)
                } finally {
                    stagingState.value = false
                }
                if (!staged) {
                    AppFeedback.showToast(appContext, currentResources.getString(CoreCommonR.string.lyric_export_failed))
                    return@launch
                }
                pendingRequestId.value = requestId
                pendingOnSuccess = onSuccess
                if (!currentPicker.launchOrShowUnavailable(context, fileName)) {
                    pendingRequestId.value = null
                    pendingOnSuccess = null
                    writeCoordinator.discardStaged(requestId, appContext)
                }
            }
        }
    }
}

@Composable
internal fun rememberAttachedLyricLrcExporter(
    shared: LyricLrcExporter?,
    onShowMessage: (String) -> Unit
): LyricLrcExporter {
    if (shared != null) {
        val currentShowMessage by rememberUpdatedState(onShowMessage)
        DisposableEffect(shared) {
            val sink: (String) -> Unit = { currentShowMessage(it) }
            shared.overrideMessageSink.value = sink
            onDispose {
                if (shared.overrideMessageSink.value === sink) shared.overrideMessageSink.value = null
            }
        }
        return shared
    }
    return rememberLyricLrcExporter(onShowMessage)
}

/** The complete song is exported, independent of the selected sharing lines. */
@Composable
internal fun LyricLrcExportButton(
    exporter: LyricLrcExporter,
    song: SongItem,
    lyrics: List<LyricEntry>,
    offsetMs: Long,
    onSuccess: () -> Unit
) {
    val sessionActive = remember { AtomicBoolean(true) }
    DisposableEffect(Unit) {
        onDispose { sessionActive.set(false) }
    }
    IconButton(
        enabled = !exporter.isExporting,
        onClick = {
            exporter.export(song, lyrics, offsetMs) {
                if (sessionActive.get()) onSuccess()
            }
        }
    ) {
        Icon(Icons.Outlined.FileDownload, stringResource(CoreCommonR.string.lyric_export_lrc))
    }
}

internal fun lyricLrcFileName(song: SongItem): String {
    val title = song.localFileName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: song.displayName()
    return title.replace(LrcUnsafeNameCharacters, "-").trim(' ', '.', '-').ifBlank { "lyrics" } + ".lrc"
}

private fun stagedLrcFile(context: Context, requestId: String): File? {
    if (!SafeRequestIdPattern.matches(requestId)) return null
    return File(File(context.cacheDir, StagedLrcDirName), "$requestId.lrc")
}

private fun writeStagedLrcFile(context: Context, requestId: String, content: String): Boolean {
    val target = stagedLrcFile(context, requestId) ?: return false
    val dir = target.parentFile ?: return false
    return runCatching {
        if (!dir.exists()) dir.mkdirs()
        val cutoff = System.currentTimeMillis() - StagedLrcMaxAgeMs
        dir.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoff) file.delete()
        }
        val tmp = File(dir, "$requestId.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
        true
    }.onFailure { error ->
        deleteStagedLrcFile(context, requestId)
        NPLogger.w("LyricExport", "Could not stage LRC cache file", error)
    }.getOrDefault(false)
}

private fun readStagedLrcFile(context: Context, requestId: String): LyricLrcPayload? {
    val target = stagedLrcFile(context, requestId) ?: return null
    return runCatching {
        target.takeIf(File::isFile)?.let { LyricLrcPayload(it.readText(Charsets.UTF_8), stagedAt = it.lastModified()) }
    }.onFailure { error -> NPLogger.w("LyricExport", "Could not read staged LRC cache file", error) }.getOrNull()
}

private fun deleteStagedLrcFile(context: Context, requestId: String) {
    val target = stagedLrcFile(context, requestId) ?: return
    runCatching {
        target.delete()
        File(target.parentFile, "$requestId.tmp").delete()
    }
}

private fun saveLyricLrc(context: Context, uri: Uri, payload: LyricLrcPayload): LyricLrcSaveOutcome {
    val document = lrcDocument(context, uri)
    // 打开来写的那一刻，已有文件的内容就清空了。先留一份，写到一半断掉时放回去
    val original = if (document.size == 0L) null else LyricLrcOriginals.keep(context, uri, document)
    if (original == null && document.existedBefore(payload.stagedAt)) return LyricLrcSaveOutcome.NotOverwritten
    var opened = false
    val written = runCatching {
        openEmptied(context, uri).use { output ->
            opened = true
            output.write(payload.text.toByteArray(Charsets.UTF_8))
        }
    }.onFailure { error ->
        // 文件由别的应用提供，除了 IO 和权限异常，它自己的运行时异常也会原样抛到这里
        NPLogger.w("LyricExport", "Could not write LRC", error)
    }.isSuccess
    if (!written) {
        if (document.size == 0L) deleteDocument(context, uri)
        // 没能打开的还是原来的样子，再写一遍反而可能弄坏
        if (opened && original != null && !putBack(context, uri, original) && original.length() > 0L) {
            LyricLrcOriginals.handOver(original)
            return LyricLrcSaveOutcome.OriginalNotPutBack
        }
    }
    original?.let(LyricLrcOriginals::discard)
    return if (written) LyricLrcSaveOutcome.Saved else LyricLrcSaveOutcome.Failed
}

private fun openEmptied(context: Context, uri: Uri): OutputStream =
    context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")

/** 存储满了、存储卡已经拔掉，或者提供文件的应用不再回答时，放不回去 */
private fun putBack(context: Context, uri: Uri, original: File): Boolean = runCatching {
    openEmptied(context, uri).use { output -> original.inputStream().use { it.copyTo(output) } }
}.onFailure { error ->
    NPLogger.w("LyricExport", "Could not put the existing file back", error)
}.isSuccess

/** 写入之前文件是什么样子，提供方没有说的是 null */
internal class LrcDocument(val size: Long?, val lastModified: Long?, val name: String?) {
    /**
     * 是不是打开选择器之前就有的文件。原来的内容一份也留不下来时，这种文件不能动
     *
     * 系统文件选择器也能选中已有文件来覆盖；选择器刚建出来的，说得出大小就是 0。
     * 有的网盘对刚建好的文件既不说大小，也没有内容可读，不能因为读不出来就拦下，不然永远导不进这些网盘，
     * 这时看最后修改时间：早于打开选择器的只能是旧文件。连时间也不说就无从分辨，按刚建好的来写
     */
    fun existedBefore(pickerOpenedAt: Long): Boolean =
        if (size != null) size > 0L else lastModified != null && lastModified < pickerOpenedAt - PickedFileClockSlackMs
}

private fun lrcDocument(context: Context, uri: Uri): LrcDocument = runCatching {
    if (!DocumentsContract.isDocumentUri(context, uri)) return@runCatching null
    val columns = arrayOf(OpenableColumns.SIZE, Document.COLUMN_LAST_MODIFIED, OpenableColumns.DISPLAY_NAME)
    context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        fun column(name: String) = cursor.getColumnIndex(name).takeIf { it >= 0 && !cursor.isNull(it) }
        LrcDocument(
            size = column(columns[0])?.let(cursor::getLong)?.takeIf { it >= 0L },
            lastModified = column(columns[1])?.let(cursor::getLong)?.takeIf { it > 0L },
            name = column(columns[2])?.let(cursor::getString)
        )
    }
}.getOrNull() ?: LrcDocument(size = null, lastModified = null, name = null)

private fun deleteDocument(context: Context, uri: Uri) {
    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
        .onFailure { error -> NPLogger.w("LyricExport", "Could not remove the unfinished LRC", error) }
}
