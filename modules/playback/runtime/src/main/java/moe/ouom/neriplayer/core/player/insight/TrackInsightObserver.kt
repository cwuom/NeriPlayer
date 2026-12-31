package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.playback.TrackInsightSourcePolicy

/** 把当前歌曲与设置接到识别任务上；两个开关都关闭时不产生任何工作。 */
internal class TrackInsightObserver(
    private val owner: TrackInsightOwner,
    private val nowPlaying: NowPlayingStateOwner,
    private val settings: () -> SettingsRepository,
    private val scheduleDownloaded: (enabled: Boolean) -> Unit,
    private val scheduleAutomatic: (enabled: Boolean) -> Unit
) {
    fun start(scope: CoroutineScope) {
        val preferences = trackInsightPreferences(settings())
        owner.observe(scope, nowPlaying.currentSong, preferences)
        scope.launch {
            preferences.map { it.parts.any }.distinctUntilChanged().collect { scheduleDownloaded(it) }
        }
        scope.launch {
            settings().settingFlow(AutoSettingsSchema.playback.autoPrepareSongsEnabled).distinctUntilChanged().collect { scheduleAutomatic(it) }
        }
    }
}

internal fun trackInsightPreferences(settings: SettingsRepository): Flow<TrackInsightPreferences> = combine(
    settings.settingFlow(AutoSettingsSchema.playback.trackChorusEnabled),
    settings.settingFlow(AutoSettingsSchema.playback.trackMoodEnabled),
    settings.settingFlow(AutoSettingsSchema.playback.trackInsightSource)
) { chorus, mood, source ->
    TrackInsightPreferences(InsightParts(chorus, mood), TrackInsightSourcePolicy.fromStorage(source))
}.distinctUntilChanged()
