package moe.ouom.neriplayer.core.player.hold

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.policy.network.PLAYBACK_NETWORK_RESUME_WINDOW_MS
import moe.ouom.neriplayer.core.player.policy.network.PlaybackNetworkResumeRequest
import moe.ouom.neriplayer.data.local.library.isPathInside
import moe.ouom.neriplayer.data.local.library.localPlaybackFilePath
import moe.ouom.neriplayer.data.local.library.localSongFilePath
import moe.ouom.neriplayer.data.local.library.removableVolumeRootOf
import moe.ouom.neriplayer.data.model.SongItem

private const val TAG = "NERI-StorageHold"

/** 存储卡重新挂上以后，媒体库和文件授权还要过一会儿才读得到文件。歌多的卡要扫描很久，后面放慢了接着等 */
private const val SOURCE_POLL_INTERVAL_MS = 500L
private const val SOURCE_POLL_ATTEMPTS = 40
private const val SLOW_SOURCE_POLL_INTERVAL_MS = 5_000L
private const val SLOW_SOURCE_POLL_ATTEMPTS = (PLAYBACK_NETWORK_RESUME_WINDOW_MS / SLOW_SOURCE_POLL_INTERVAL_MS).toInt()

/** 存储卷变化。[path] 是卷的根，例如 /storage/1234-5678 */
internal sealed interface StorageVolumeEvent {
    val path: String

    /** 系统正在卸载：还占着卡上文件的应用过几秒会被结束掉 */
    data class Ejecting(override val path: String) : StorageVolumeEvent
    data class Mounted(override val path: String) : StorageVolumeEvent
}

internal interface PlaybackStorageHoldPort {
    val currentSong: SongItem?
    /** 正在放的地址；还没解析出来时为 null */
    val playingUrl: String?
    val queue: List<SongItem>
    fun isVolumeMounted(root: String): Boolean
    /** 看不出 [song] 的路径时，正在放的文件是不是在 [volumeRoot] 上 */
    fun isPlayingFromVolume(song: SongItem, volumeRoot: String): Boolean
    suspend fun isSourceReadable(song: SongItem): Boolean
    /** 暂停时播放器仍占着文件，交还它，之后点播放从 [positionMs] 继续 */
    fun rememberPosition(song: SongItem, positionMs: Long)
}

/**
 * 正在放的歌所在的存储卡或 U 盘被弹出时停在原位并松开文件，插回来以后接着放。
 *
 * 不松开文件的话系统会直接结束整个应用；拔掉以后继续放则会一首接一首失败，把队列跳光。
 * 只在主线程使用
 */
internal class PlaybackStorageHold(
    private val held: HeldPlayback,
    private val port: PlaybackStorageHoldPort,
    private val scope: () -> CoroutineScope
) {
    private class Pending(val volumeRoot: String, val request: PlaybackNetworkResumeRequest)

    private var pending: Pending? = null
    private var waitingForSource: Job? = null

    /** 用户在等待期间换了歌、点了播放，或者等得太久，都不再算数 */
    private fun activePending(): Pending? = pending?.takeIf { held.canResume(it.request) }

    fun onVolumeEvent(event: StorageVolumeEvent) = when (event) {
        is StorageVolumeEvent.Ejecting -> onEjecting(event.path)
        is StorageVolumeEvent.Mounted -> onMounted(event.path)
    }

    /**
     * 播放失败时调用。[canSkip] 表示这首歌还没开始放，队列里只要还有放得了的歌就照常换下一首；
     * 整个队列都在没连上的卡里时停在这一首，不把它跳光
     */
    fun holdIfVolumeMissing(reason: String, canSkip: Boolean): Boolean {
        if (!held.playbackRequested) return false
        val song = port.currentSong ?: return false
        val root = sourcePath(song)?.let(::removableVolumeRootOf) ?: return false
        if (port.isVolumeMounted(root)) return false
        if (canSkip && hasPlayableElsewhere(root)) return false
        hold(song, root, "storage_missing:$reason")
        return true
    }

    private fun onEjecting(path: String) {
        // 弹出、卸载、移除会接连通知几次，处理过第一次就没有打开的文件了
        if (activePending() != null || !held.sourceOpen) return
        val song = port.currentSong ?: return
        if (!isSourceInside(song, path)) return
        held.releaseBehindRoom()?.let { positionMs ->
            port.rememberPosition(song, positionMs)
            NPLogger.i(TAG, "released the local player behind a room: id=${song.id}, positionMs=$positionMs")
            return
        }
        if (held.playbackRequested) {
            hold(song, path.trimEnd('/'), "storage_ejected")
            return
        }
        val request = held.stop(song, "storage_ejected_while_paused")
        port.rememberPosition(song, request.positionMs)
        NPLogger.i(TAG, "released a paused song on the ejected volume: id=${song.id}, positionMs=${request.positionMs}")
    }

    private fun hold(song: SongItem, volumeRoot: String, reason: String) {
        val request = held.stop(song, reason)
        // 等得太久，或者用户自己点了播放，也从停下的地方继续
        port.rememberPosition(song, request.positionMs)
        waitingForSource?.cancel()
        pending = Pending(volumeRoot, request)
        held.notice(CoreCommonR.string.player_playback_waiting_for_storage)
        NPLogger.w(TAG, "holding playback until storage returns: reason=$reason, id=${song.id}, positionMs=${request.positionMs}")
    }

    private fun onMounted(path: String) {
        val waiting = activePending() ?: return
        if (!isPathInside(waiting.volumeRoot, path) || waitingForSource?.isActive == true) return
        val song = port.currentSong ?: return
        waitingForSource = scope().launch {
            if (awaitReadable(song, waiting)) {
                pending = null
                held.resume(waiting.request)
            }
        }
    }

    /** 等到能读为止；等待期间不再算数（换了歌、点了播放、等得太久）就返回 false */
    private suspend fun awaitReadable(song: SongItem, waiting: Pending): Boolean {
        repeat(SOURCE_POLL_ATTEMPTS + SLOW_SOURCE_POLL_ATTEMPTS) { attempt ->
            val readable = port.isSourceReadable(song)
            if (waiting !== activePending()) return false
            if (readable) return true
            if (attempt == SOURCE_POLL_ATTEMPTS) {
                NPLogger.w(TAG, "storage is back but the song is still not readable: id=${song.id}")
            }
            delay((if (attempt < SOURCE_POLL_ATTEMPTS) SOURCE_POLL_INTERVAL_MS else SLOW_SOURCE_POLL_INTERVAL_MS).milliseconds)
        }
        return false
    }

    private fun isSourceInside(song: SongItem, volumeRoot: String): Boolean {
        if (isPlayingOnline()) return false
        val path = sourcePath(song) ?: return port.isPlayingFromVolume(song, volumeRoot)
        return isPathInside(path, volumeRoot)
    }

    private fun isPlayingOnline(): Boolean = port.playingUrl.orEmpty().let { url ->
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
    }

    /** 在线播放时歌曲自己的本地路径不算数；看不出路径的播放地址（媒体库编号）才用歌曲记下的路径 */
    private fun sourcePath(song: SongItem): String? =
        if (isPlayingOnline()) null else localPlaybackFilePath(port.playingUrl) ?: localSongFilePath(song)

    private fun hasPlayableElsewhere(missingRoot: String): Boolean {
        val mounted = HashMap<String, Boolean>().apply { put(missingRoot, false) }
        val queue = port.queue
        // 「不喜欢」名单里的歌换不过去
        val skips = queueSkipsIn(queue)
        return queue.indices.any { at ->
            val root = localSongFilePath(queue[at])?.let(::removableVolumeRootOf)
            !skips(at) && (root == null || mounted.getOrPut(root) { port.isVolumeMounted(root) })
        }
    }
}
