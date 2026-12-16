package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate

private const val TAG = "PlaylistImportPreview"

internal data class ImportPreviewState(
    /** 正在试听的候选，见 [ImportMatchCandidate.key] */
    val key: String,
    /** false 表示还在取播放地址或缓冲 */
    val playing: Boolean = false,
    val fraction: Float = 0f
)

/** 试听对播放器的依赖，测试里换成假的 */
internal interface ImportPreviewEngine {
    /** 一起听期间暂停本机会连带暂停整个房间，所以不提供试听 */
    val blocked: Boolean

    /** 应用自己的播放器是否处于播放状态 */
    val mainPlaying: StateFlow<Boolean>

    fun pauseMain()

    fun resumeMain()

    /** 取不到播放地址时返回 null */
    suspend fun resolveUrl(candidate: ImportMatchCandidate): String?

    /**
     * 播完返回 true；被系统打断（拔耳机、别的应用抢走声音）返回 false。
     * 协程取消时立即停止并释放。
     */
    suspend fun play(url: String, onProgress: (fraction: Float) -> Unit): Boolean
}

/**
 * 核对页的试听。用单独的播放器，不改动播放队列和播放记录；
 * 应用正在放歌时先暂停，试听结束再接着放。
 */
internal class PlaylistImportPreview(
    private val scope: CoroutineScope,
    private val engine: ImportPreviewEngine
) {
    private val _state = MutableStateFlow<ImportPreviewState?>(null)
    val state: StateFlow<ImportPreviewState?> = _state

    private val _notices = MutableSharedFlow<PlaylistImportNotice>(extraBufferCapacity = 2)
    val notices: SharedFlow<PlaylistImportNotice> = _notices

    private var job: Job? = null
    private var pausedMain = false

    /** 再点一次同一首就停；点另一首直接切过去 */
    fun toggle(candidate: ImportMatchCandidate) {
        if (_state.value?.key == candidate.key) {
            stop()
            return
        }
        if (engine.blocked) {
            _notices.tryEmit(PlaylistImportNotice.PREVIEW_BLOCKED)
            return
        }
        job?.cancel()
        _state.value = ImportPreviewState(candidate.key)
        job = scope.launch { run(candidate) }
    }

    fun stop() = finish(resumeMain = true)

    private fun finish(resumeMain: Boolean) {
        job?.cancel()
        job = null
        _state.value = null
        if (!pausedMain) return
        pausedMain = false
        if (resumeMain) engine.resumeMain()
    }

    private suspend fun run(candidate: ImportMatchCandidate) {
        try {
            val url = engine.resolveUrl(candidate)
            if (url == null) {
                fail()
                return
            }
            if (engine.mainPlaying.value) {
                pausedMain = true
                engine.pauseMain()
            }
            // 被系统打断时让原来的歌也停着，否则拔掉耳机后会从扬声器里接着放
            val completed = playPreview(candidate.key, url)
            finish(resumeMain = completed)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(TAG, "preview failed: ${error.message}")
            fail()
        }
    }

    private suspend fun playPreview(key: String, url: String): Boolean = coroutineScope {
        val watcher = launch {
            // 用户在试听期间自己点了播放，就把声音让给他，不再多恢复一次
            engine.mainPlaying.first { !it }
            engine.mainPlaying.first { it }
            finish(resumeMain = false)
        }
        val completed = engine.play(url) { fraction ->
            _state.update { if (it?.key == key) it.copy(playing = true, fraction = fraction) else it }
        }
        watcher.cancel()
        completed
    }

    private fun fail() {
        _notices.tryEmit(PlaylistImportNotice.PREVIEW_FAILED)
        finish(resumeMain = true)
    }
}
