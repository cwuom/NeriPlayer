package moe.ouom.neriplayer.data.local.refresh

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.provider.MediaStore
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult

internal typealias ScanImport = suspend (
    folderUri: Uri?,
    scanned: List<SongItem>,
    selected: List<SongItem>,
    import: suspend () -> LocalPlaylistSongAddResult
) -> LocalPlaylistSongAddResult

internal fun interface FolderRemoval {
    suspend fun forget(directory: String): suspend () -> Unit
}

/** 决定什么时候刷新：开启时、打开「文件夹」或「已下载的歌曲」时、系统媒体库变化时 */
class LocalLibraryAutoRefresh internal constructor(
    private val scope: CoroutineScope,
    private val enabled: Flow<Boolean>,
    private val mediaChanges: Flow<Unit>,
    private val refresh: suspend () -> Unit,
    private val recordScan: suspend (folderUri: Uri?, songs: List<SongItem>) -> Unit,
    private val scanImport: ScanImport,
    private val folderRemoval: FolderRemoval = FolderRemoval { {} }
) {
    constructor(context: Context, scope: CoroutineScope, enabled: Flow<Boolean>) :
        this(context, scope, enabled, LocalLibraryRefresher(context))

    private constructor(
        context: Context,
        scope: CoroutineScope,
        enabled: Flow<Boolean>,
        refresher: LocalLibraryRefresher
    ) : this(
        scope = scope,
        enabled = enabled,
        mediaChanges = audioMediaChanges(context.applicationContext),
        refresh = { refresher.refresh() },
        recordScan = refresher::recordScan,
        scanImport = refresher::importScan,
        folderRemoval = FolderRemoval { directory ->
            val forgotten = refresher.forgetFolder(directory)
            suspend { refresher.resumeSources(forgotten) }
        }
    )

    private val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun start() {
        scope.launch {
            enabled.distinctUntilChanged().collectLatest { on -> if (on) refreshOnTriggers() }
        }
    }

    fun requestRefresh() {
        requests.tryEmit(Unit)
    }

    fun onScanCompleted(folderUri: Uri?, songs: List<SongItem>) {
        scope.launch {
            try {
                recordScan(folderUri, songs)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "记录本地音乐扫描失败: ${error.message}")
            }
        }
    }

    /** 用 [import] 把 [selected] 写入歌单，同时记下这次扫描列出的全部文件；任一步失败都会抛出 */
    suspend fun importScan(
        folderUri: Uri?,
        scanned: List<SongItem>,
        selected: List<SongItem>,
        import: suspend () -> LocalPlaylistSongAddResult
    ): LocalPlaylistSongAddResult = scanImport(folderUri, scanned, selected, import)

    /** 用户移除了 [directory]，以后不再自动扫描它；返回值用来撤销 */
    suspend fun forgetFolder(directory: String): suspend () -> Unit = folderRemoval.forget(directory)

    private suspend fun refreshOnTriggers() = coroutineScope {
        // merge 会忽略 conflate 的丢弃策略，用单独的通道才能把间隔内的通知合并成一次
        val triggers = Channel<Unit>(Channel.CONFLATED)
        launch { settledTriggers().collect { triggers.send(Unit) } }
        for (trigger in triggers) {
            refreshSafely()
            delay(MIN_REFRESH_INTERVAL)
        }
    }

    /** 复制一批文件会连续通知，等安静下来再扫描 */
    @OptIn(FlowPreview::class)
    private fun settledTriggers(): Flow<Unit> = merge(
        requests.onStart { emit(Unit) }.debounce(REQUEST_DEBOUNCE),
        mediaChanges
            .catch { NPLogger.w(TAG, "无法监听系统媒体库变化: ${it.message}") }
            .debounce(MEDIA_CHANGE_DEBOUNCE)
    )

    private suspend fun refreshSafely() {
        try {
            refresh()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 存储空间不足等问题下次触发时再试，不能让后台任务的异常结束整个应用
            NPLogger.w(TAG, "本地音乐自动刷新失败: ${error.message}")
        }
    }

    internal companion object {
        private const val TAG = "LocalLibraryRefresh"
        val REQUEST_DEBOUNCE = 300.milliseconds
        val MEDIA_CHANGE_DEBOUNCE = 3.seconds
        val MIN_REFRESH_INTERVAL = 20.seconds
    }
}

private fun audioMediaChanges(context: Context): Flow<Unit> = callbackFlow {
    val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            trySend(Unit)
        }
    }
    context.contentResolver.registerContentObserver(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        /* notifyForDescendants = */ true,
        observer
    )
    awaitClose { context.contentResolver.unregisterContentObserver(observer) }
}
