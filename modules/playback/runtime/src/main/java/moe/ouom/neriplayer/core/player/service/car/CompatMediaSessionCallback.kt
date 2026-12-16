// 支持库会话类已标记弃用，但 AOSP 蓝牙仍按它的约定读写随机和循环
@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.core.player.service.car

import android.content.Intent
import android.media.session.MediaSession
import android.os.Bundle
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media3.common.Player

/** 会话收到的随机和循环设置，取值已经校验并换成播放器的 */
internal interface SessionPlaybackModeCallback {
    fun onSetShuffleEnabled(enabled: Boolean)
    fun onSetPlayerRepeatMode(repeatMode: Int)
}

/**
 * 把支持库会话收到的控制转给 [delegate]，随机和循环的设置转给 [modes]。
 *
 * 系统的媒体会话没有随机和循环，AOSP 蓝牙栈（AVRCP 播放器设置）和部分车机用支持库的扩展
 * 读写这两项：先向会话索要扩展 Binder，再发送支持库约定的设置动作。这两步都由支持库的会话回调
 * 应答，所以会话要装支持库的回调；其余控制仍由 [delegate] 处理，行为不变。
 */
internal class CompatMediaSessionCallback(
    private val delegate: MediaSession.Callback,
    private val modes: SessionPlaybackModeCallback? = delegate as? SessionPlaybackModeCallback,
) : MediaSessionCompat.Callback() {
    // delegate 没有挂到会话上，它不处理的按键返回 false，再由支持库回调交给系统默认处理
    override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean = delegate.onMediaButtonEvent(mediaButtonEvent)

    override fun onPlay() = delegate.onPlay()
    override fun onPause() = delegate.onPause()
    override fun onStop() = delegate.onStop()
    override fun onSkipToNext() = delegate.onSkipToNext()
    override fun onSkipToPrevious() = delegate.onSkipToPrevious()
    override fun onSkipToQueueItem(id: Long) = delegate.onSkipToQueueItem(id)
    override fun onSeekTo(pos: Long) = delegate.onSeekTo(pos)

    override fun onPlayFromMediaId(mediaId: String, extras: Bundle?) = delegate.onPlayFromMediaId(mediaId, extras)
    override fun onPlayFromSearch(query: String, extras: Bundle?) = delegate.onPlayFromSearch(query, extras)
    override fun onPrepare() = delegate.onPrepare()
    override fun onPrepareFromMediaId(mediaId: String, extras: Bundle?) =
        delegate.onPrepareFromMediaId(mediaId, extras)
    override fun onPrepareFromSearch(query: String, extras: Bundle?) = delegate.onPrepareFromSearch(query, extras)

    override fun onCustomAction(action: String, extras: Bundle?) = delegate.onCustomAction(action, extras)

    override fun onSetShuffleMode(shuffleMode: Int) {
        shuffleEnabledFromSession(shuffleMode)?.let { modes?.onSetShuffleEnabled(it) }
    }

    override fun onSetRepeatMode(repeatMode: Int) {
        playerRepeatModeFromSession(repeatMode)?.let { modes?.onSetPlayerRepeatMode(it) }
    }
}

/** 播放器只有整个队列的随机，分组随机按开启处理 */
internal fun shuffleEnabledFromSession(shuffleMode: Int): Boolean? = when (shuffleMode) {
    PlaybackStateCompat.SHUFFLE_MODE_NONE -> false
    PlaybackStateCompat.SHUFFLE_MODE_ALL, PlaybackStateCompat.SHUFFLE_MODE_GROUP -> true
    else -> null
}

internal fun sessionShuffleMode(enabled: Boolean): Int =
    if (enabled) PlaybackStateCompat.SHUFFLE_MODE_ALL else PlaybackStateCompat.SHUFFLE_MODE_NONE

/** 播放器只有整个队列的循环，分组循环按列表循环处理 */
internal fun playerRepeatModeFromSession(repeatMode: Int): Int? = when (repeatMode) {
    PlaybackStateCompat.REPEAT_MODE_NONE -> Player.REPEAT_MODE_OFF
    PlaybackStateCompat.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ONE
    PlaybackStateCompat.REPEAT_MODE_ALL, PlaybackStateCompat.REPEAT_MODE_GROUP -> Player.REPEAT_MODE_ALL
    else -> null
}

internal fun sessionRepeatMode(playerRepeatMode: Int): Int = when (playerRepeatMode) {
    Player.REPEAT_MODE_ONE -> PlaybackStateCompat.REPEAT_MODE_ONE
    Player.REPEAT_MODE_ALL -> PlaybackStateCompat.REPEAT_MODE_ALL
    else -> PlaybackStateCompat.REPEAT_MODE_NONE
}
