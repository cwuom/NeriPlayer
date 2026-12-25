package moe.ouom.neriplayer.core.player.service.car

import android.content.Intent
import android.media.session.MediaSession
import android.os.Bundle
import android.view.KeyEvent
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.service.presentation.mediaButtonKeyEvent
import moe.ouom.neriplayer.core.player.service.car.library.CarMediaLibrary
import moe.ouom.neriplayer.core.player.service.car.library.CarPlaybackSelection

private const val TAG = "NERI-MediaSession"
private const val SEEK_KEY_STEP_MS = 10_000L

internal interface CarMediaSessionControlPort {
    fun runWhenReady(source: String, action: () -> Unit)
    fun runWhenLibraryReady(source: String, action: () -> Unit)
    fun library(): CarMediaLibrary
    fun resume()
    fun playSelection(selection: CarPlaybackSelection)
    fun playQueueItem(id: Long)
    fun pause(source: String, stopService: Boolean)
    fun next()
    fun previous()
    fun seek(positionMs: Long)
    fun seekBy(deltaMs: Long)
    fun customAction(action: String, extras: Bundle?)
    fun changePlaybackMode(command: CarPlaybackModeCommand)
    /** 与通知栏播放按钮一致的"正在播放"判定，线控单击据此切换播放/暂停 */
    fun isPlaybackActive(): Boolean
    fun scheduleMediaButtonClickTimeout(action: () -> Unit): () -> Unit
}

internal class CarMediaSessionCallback(
    private val port: CarMediaSessionControlPort,
) : MediaSession.Callback(), SessionPlaybackModeCallback {
    private sealed interface PreparedRequest {
        data class MediaId(val id: String) : PreparedRequest
        data class Search(val query: String) : PreparedRequest
    }

    private var preparedRequest: PreparedRequest? = null
    private var requestGeneration = 0L
    private val multiClick = MediaButtonMultiClickDetector(port::scheduleMediaButtonClickTimeout, ::onMultiClick)

    override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
        val event = mediaButtonKeyEvent(mediaButtonIntent) ?: return super.onMediaButtonEvent(mediaButtonIntent)
        return handleMediaButtonKey(event.keyCode, event.action, event.repeatCount) ||
            super.onMediaButtonEvent(mediaButtonIntent)
    }

    internal fun handleMediaButtonKey(keyCode: Int, action: Int, repeatCount: Int): Boolean =
        multiClick.onKey(keyCode, action, repeatCount) || handleStopKey(keyCode, action, repeatCount) ||
            handleSeekKey(keyCode, action)

    /** 电视遥控器和部分方向盘上的快进快退键；按住时系统会连发，就一直往前或往后走 */
    private fun handleSeekKey(keyCode: Int, action: Int): Boolean {
        val delta = when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> SEEK_KEY_STEP_MS
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> -SEEK_KEY_STEP_MS
            else -> return false
        }
        if (action == KeyEvent.ACTION_DOWN) dispatch("seek_key") { port.seekBy(delta) }
        return true
    }

    /**
     * 车机切换音源或熄火时经蓝牙 AVRCP 发来的停止键，系统转成 KEYCODE_MEDIA_STOP 投给会话。
     * 系统默认处理只在会话声明 ACTION_STOP 时才调用 onStop，而会话有意不声明它，
     * 这里直接按停止处理，否则按键被丢弃，车机切走音源后手机仍在播放。
     */
    private fun handleStopKey(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_MEDIA_STOP) return false
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) onStop()
        return true
    }

    fun cancelPendingMediaButtonClicks() = multiClick.cancel()

    private fun onMultiClick(clickCount: Int) = when (clickCount) {
        1 -> if (port.isPlaybackActive()) onPause() else onPlay()
        2 -> onSkipToNext()
        else -> onSkipToPrevious()
    }

    fun cancelPendingPlaybackRequests() {
        requestGeneration += 1L
        preparedRequest = null
    }

    override fun onPlay() {
        val generation = ++requestGeneration
        val request = preparedRequest
        preparedRequest = null
        NPLogger.d(TAG, "media session command: play, prepared=${request != null}")
        port.runWhenReady("media_session_play") {
            if (generation != requestGeneration) return@runWhenReady
            if (request == null) port.resume()
            else port.runWhenLibraryReady("media_session_prepared_play") {
                if (generation == requestGeneration) playPrepared(request)
            }
        }
    }

    override fun onPlayFromMediaId(mediaId: String, extras: Bundle?) {
        preparedRequest = null
        dispatchLookup("play_id") {
            port.library().resolveId(mediaId)?.let(port::playSelection) ?: NPLogger.w(TAG, "media id not found: $mediaId")
        }
    }

    override fun onPlayFromSearch(query: String, extras: Bundle?) {
        preparedRequest = null
        if (query.isBlank()) {
            dispatch("play_search") { port.resume() }
            return
        }
        dispatchLookup("play_search") {
            port.library().resolveSearch(query)?.let(port::playSelection)
                ?: NPLogger.w(TAG, "voice search matched nothing: queryLength=${query.length}")
        }
    }

    override fun onPrepare() {
        cancelPendingPlaybackRequests()
    }

    override fun onPrepareFromMediaId(mediaId: String, extras: Bundle?) {
        requestGeneration += 1L
        preparedRequest = PreparedRequest.MediaId(mediaId)
    }

    override fun onPrepareFromSearch(query: String, extras: Bundle?) {
        requestGeneration += 1L
        preparedRequest = query.takeUnless(String::isBlank)?.let(PreparedRequest::Search)
    }

    override fun onSkipToQueueItem(id: Long) {
        preparedRequest = null
        dispatch("queue_item") { port.playQueueItem(id) }
    }

    override fun onPause() = dispatch("pause") { port.pause("media_session_pause", false) }

    override fun onStop() = dispatch("stop") { port.pause("media_session_stop", true) }

    override fun onSkipToNext() {
        preparedRequest = null
        dispatch("next") { port.next() }
    }

    override fun onSkipToPrevious() {
        preparedRequest = null
        dispatch("previous") { port.previous() }
    }

    override fun onSeekTo(pos: Long) = dispatch("seek") { port.seek(pos) }

    override fun onCustomAction(action: String, extras: Bundle?) = port.runWhenReady("media_session_custom_action") {
        NPLogger.d(TAG, "media session custom action: $action")
        val modeCommand = CarPlaybackModeCommand.fromCustomAction(action)
        if (modeCommand != null) port.changePlaybackMode(modeCommand) else port.customAction(action, extras)
    }

    override fun onSetShuffleEnabled(enabled: Boolean) = port.runWhenReady("media_session_set_shuffle") {
        NPLogger.d(TAG, "media session command: set shuffle=$enabled")
        port.changePlaybackMode(CarPlaybackModeCommand.SetShuffle(enabled))
    }

    override fun onSetPlayerRepeatMode(repeatMode: Int) = port.runWhenReady("media_session_set_repeat") {
        NPLogger.d(TAG, "media session command: set repeat=$repeatMode")
        port.changePlaybackMode(CarPlaybackModeCommand.SetRepeat(repeatMode))
    }

    private fun playPrepared(request: PreparedRequest) {
        val library = port.library()
        val selection = when (request) {
            is PreparedRequest.MediaId -> library.resolveId(request.id)
            is PreparedRequest.Search -> library.resolveSearch(request.query)
        }
        selection?.let(port::playSelection) ?: NPLogger.w(TAG, "prepared media session request no longer resolves")
    }

    private fun dispatch(source: String, action: () -> Unit) {
        requestGeneration += 1L
        NPLogger.d(TAG, "media session command: $source")
        port.runWhenReady("media_session_$source", action)
    }

    private fun dispatchLookup(source: String, action: () -> Unit) {
        val generation = ++requestGeneration
        NPLogger.d(TAG, "media session command: $source")
        port.runWhenLibraryReady("media_session_$source") {
            if (generation == requestGeneration) action()
            else NPLogger.d(TAG, "media session command superseded before library was ready: $source")
        }
    }
}
