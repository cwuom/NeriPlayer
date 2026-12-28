package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.playback.start.stage.PendingMediaLoad
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackRequestOpening
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackSongHydration
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartAdmission
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartAnnouncement
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartPrefetch
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartRequest
import moe.ouom.neriplayer.core.player.playback.start.stage.PlaybackStartRun
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefresher
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

/**
 * 放队列里的某一首
 *
 * 这里只管先后顺序，每一步由自己的类来做：能不能放、换上新的歌、开始新的请求、播放器停下等地址，
 * 最后在后台找地址并起播
 */
internal class SongPlaybackStart(
    private val admission: PlaybackStartAdmission,
    private val prefetch: PlaybackStartPrefetch,
    private val announcement: PlaybackStartAnnouncement,
    private val opening: PlaybackRequestOpening,
    val hydration: PlaybackSongHydration,
    private val urlRefresher: PlaybackUrlRefresher,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val dlnaPlayback: DlnaPlaybackBridge,
    private val pendingLoad: PendingMediaLoad,
    private val playbackRun: PlaybackStartRun,
) {
    fun playAtIndex(
        index: Int,
        resumePositionMs: Long = 0L,
        useTrackTransitionFade: Boolean = false,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        forceStartupProtectionFade: Boolean = false,
        startPlanOverride: PlaybackStartPlan? = null,
        startPaused: Boolean = false,
        allowRememberedLongFormPosition: Boolean =
            commandSource == PlaybackCommandSource.LOCAL
    ) {
        val song = admission.songAt(index, commandSource) ?: return
        val startPositionMs = admission.startPosition(song, resumePositionMs, allowRememberedLongFormPosition)
        val useUsbTransitionProtection = admission.needsUsbTransitionProtection()
        NPLogger.d(
            "NERI-PlayerManager",
            "playAtIndex: index=$index, id=${song.id}, song=${song.name}, resumePositionMs=$startPositionMs, " +
                "transitionFade=$useTrackTransitionFade, usbTransitionProtection=$useUsbTransitionProtection, " +
                "source=$commandSource, forceStartupProtectionFade=$forceStartupProtectionFade, " +
                "nextToken=${opening.nextToken}, stack=[${debugStackHint()}]"
        )
        prefetch.onRequested(song)
        announcement.announce(song, commandSource, startPositionMs, startPaused)
        val requestToken = opening.open(song, allowRememberedLongFormPosition)
        hydration.hydrate(index, song, requestToken)
        urlRefresher.cancelUrlRefreshIfNotReusableForPendingLoad(
            song = song,
            resumePositionMs = startPositionMs,
            requestGeneration = requestToken,
            commandSource = commandSource
        )
        playbackProgressOwner.clearPendingSeekPosition()
        val request = PlaybackStartRequest(
            song = song,
            requestToken = requestToken,
            resumePositionMs = startPositionMs,
            useTrackTransitionFade = useTrackTransitionFade,
            useUsbTransitionProtection = useUsbTransitionProtection,
            commandSource = commandSource,
            forceStartupProtectionFade = forceStartupProtectionFade,
            startPlanOverride = startPlanOverride,
            startPaused = startPaused
        )
        if (dlnaPlayback.tryInterceptPlayAtIndex(song, startPositionMs, startPaused, requestToken) { playbackRun.mayCast(request) }) return
        pendingLoad.enter(startPositionMs)
        playbackRun.launch(request)
    }
}

internal interface SongPlaybackStartTransportPort {
    fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean)
    fun stopCurrentPlaybackForListenTogetherAwaitingStream()
}
