package moe.ouom.neriplayer.core.player.playback.start.stage

import android.os.SystemClock
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

/** 一次起播，从点下一首歌到交给播放器都用这一份。[requestToken] 不再是最新的，说明中途又换了歌 */
internal class PlaybackStartRequest(
    val song: SongItem,
    val requestToken: Long,
    val resumePositionMs: Long,
    val useTrackTransitionFade: Boolean,
    val useUsbTransitionProtection: Boolean,
    val commandSource: PlaybackCommandSource,
    val forceStartupProtectionFade: Boolean,
    val startPlanOverride: PlaybackStartPlan?,
    val startPaused: Boolean,
) {
    val startedAtMs = SystemClock.elapsedRealtime()

    /** 用户自己点的，并且马上要出声 */
    val playsForUser: Boolean get() = commandSource == PlaybackCommandSource.LOCAL && !startPaused
}
