@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.heartbeat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackSelector
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository

internal object PlayerManagerPlaybackHeartbeatPort : PlaybackHeartbeatPort {
    override fun scheduleStatePersist(debounceMs: Long) =
        PlayerManager.statePersistence.scheduleStatePersist(debounceMs = debounceMs)

    override fun updateCurrentQueue(bumpDisplayRevision: Boolean, transform: (PlayerQueueSnapshot) -> PlayerQueueSnapshot?): PlayerQueueSnapshot? =
        PlayerManager.updateCurrentQueue(bumpDisplayRevision, transform)

    override fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>?, currentIndex: Int?, positionMs: Long?, shouldPlay: Boolean?) =
        PlayerManager.emitPlaybackCommand(type, source, queue, currentIndex, positionMs, shouldPlay)
}

/** 由 `app` 的 DI 容器在启动时安装一次。 */
fun installHeartbeatSelector(selector: HeartbeatNextTrackSelector) = PlayerManager.heartbeat.installHeartbeatSelector(selector)

/** 由 `app` 的 DI 容器在启动时安装一次官方仓库引用，用来判断登录态。 */
fun installHeartbeatOfficialRepository(repository: NeteasePlaymodeIntelligenceRepository) =
    PlayerManager.heartbeat.installHeartbeatOfficialRepository(repository)

/** 由 `app` 的 DI 容器在启动时安装一次，之后切歌和电台补歌都避开 [entries] 里的歌。[enabled] 是用户的开关 */
fun installPlaybackDislikes(
    entries: Flow<List<DislikeEntry>>,
    enabled: Flow<Boolean>,
    scope: CoroutineScope,
    record: DislikeOutcomeRecorder,
    onReleased: (SongItem, DislikeEntry) -> Unit,
) {
    PlaybackDislikes.installed = PlaybackDislikes(
        entries, enabled, scope, record, queueIsShared = { PlayerScriptPort.queueIsShared }, onReleased, ::retargetNextSong
    )
}

/** 下一首可能换了，预取和投屏预排要重新对准。[moreBlocked] 时心动模式后面能放的也可能不够了 */
private fun retargetNextSong(moreBlocked: Boolean) {
    PlayerManager.mainScope.launch {
        if (moreBlocked) PlayerManager.heartbeat.heartbeatOnMoreBlocked()
        PlayerManager.genericUrlPrefetch.retargetNextTrack()
        DlnaCastManager.invalidateQueuedNext()
    }
}
