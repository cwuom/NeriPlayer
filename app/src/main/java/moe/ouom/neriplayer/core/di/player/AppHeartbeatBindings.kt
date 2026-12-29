package moe.ouom.neriplayer.core.di.player

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlaybackUserNotice
import moe.ouom.neriplayer.core.player.heartbeat.OfficialHeartbeatSource
import moe.ouom.neriplayer.core.player.heartbeat.installHeartbeatOfficialRepository
import moe.ouom.neriplayer.core.player.heartbeat.installHeartbeatSelector
import moe.ouom.neriplayer.core.player.heartbeat.installPlaybackDislikes
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackCoordinator
import moe.ouom.neriplayer.core.startup.logging.resubscribeOnFailure
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

/**
 * 心动模式依赖接线：`playback/logic` 只认识选歌抽象，网易云官方源在 `playback/runtime`，
 * 由这里在 `app` 侧组装后一次性注入，避免 `logic` 反向依赖 `platform` / `local`。
 */
internal fun installHeartbeatDependencies() {
    val officialRepository = AppContainer.heartbeatOfficialRepository
    installHeartbeatOfficialRepository(officialRepository)
    // 「不喜欢」名单：网易云没有对应接口，只能本地存。心动补歌、电台补歌和切歌都用它
    val dislikes = AppContainer.dislikedSongRepo
    val officialSource = OfficialHeartbeatSource(
        repository = officialRepository,
        dislikedSongRepository = dislikes,
        onSuppressReleased = ::tellDislikeReleased,
    )
    installHeartbeatSelector(HeartbeatNextTrackCoordinator(officialSource = officialSource))
    installPlaybackDislikes(
        entries = dislikes.entriesFlow.resubscribeOnFailure("dislike list"),
        enabled = AppContainer.settingsRepo.settingFlow(AutoSettingsSchema.playback.dislikeListInPlaybackEnabled)
            .resubscribeOnFailure("dislikeListInPlayback"),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        record = { rejected, released -> dislikes.recordBatchOutcome(rejected, released) },
        onReleased = ::tellDislikeReleased
    )
}

private fun tellDislikeReleased(song: SongItem, entry: DislikeEntry) {
    heartbeatReleaseMessage(AppContainer.applicationContext, song, entry)?.let(PlaybackUserNotice::show)
}

internal fun heartbeatReleaseMessage(context: Context, song: SongItem, entry: DislikeEntry): String? {
    val count = entry.suppressCount ?: return null
    return when (entry.kind) {
        DislikeKind.SONG -> context.getString(CoreCommonR.string.heartbeat_dislike_released_song, song.name, count)
        DislikeKind.ARTIST -> context.getString(
            CoreCommonR.string.heartbeat_dislike_released_artist,
            entry.title?.takeIf { it.isNotBlank() } ?: song.artist,
            count,
            song.name,
        )
    }
}
