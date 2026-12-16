package moe.ouom.neriplayer.ui.screen.history.stats.mood

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.playback.TrackInsightSourcePolicy
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.stats.insight.MoodListeningInsights
import moe.ouom.neriplayer.data.stats.insight.MoodTrackListening
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository

/** 统计列表可见行的情绪，键是统计记录自己的 identityKey。 */
internal val LocalTrackMoods = compositionLocalOf<Map<String, TrackMood>> { emptyMap() }

@Composable
internal fun rememberTrackMoods(
    identityKeys: List<String>,
    insights: TrackInsightRepository = AppContainer.trackInsightRepo,
    settings: SettingsRepository = AppContainer.settingsRepo
): State<Map<String, TrackMood>> = remember(identityKeys, insights, settings) {
    observeWhenMoodEnabled(settings, emptyMap()) { insights.observeMoods(identityKeys, it) }
}.collectAsState(emptyMap())

/** 时段内的情绪汇总；识别结果或收听记录变化时重算，关闭识别后为 null。 */
@Composable
internal fun rememberMoodListening(
    query: PlaybackStatsQuery,
    stats: PlaybackStatsRepository = AppContainer.playbackStatsRepo,
    insights: TrackInsightRepository = AppContainer.trackInsightRepo,
    settings: SettingsRepository = AppContainer.settingsRepo
): State<MoodListeningInsights?> = key(query) {
    remember(query, stats, insights, settings) { observeMoodListening(query, stats, insights, settings) }
        .collectAsState(null)
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun observeMoodListening(
    query: PlaybackStatsQuery,
    stats: PlaybackStatsRepository,
    insights: TrackInsightRepository,
    settings: SettingsRepository
): Flow<MoodListeningInsights?> = observeWhenMoodEnabled<MoodListeningInsights?>(settings, null) { source ->
    combine(stats.revisionFlow, insights.observeRevision(), ::Pair)
        .mapLatest { insights.readMoodListening(query, source) }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> observeWhenMoodEnabled(
    settings: SettingsRepository,
    disabled: T,
    observe: (InsightSource) -> Flow<T>
): Flow<T> = combine(
    settings.settingFlow(AutoSettingsSchema.playback.trackMoodEnabled),
    settings.settingFlow(AutoSettingsSchema.playback.trackInsightSource),
    ::Pair
).flatMapLatest { (enabled, source) ->
    if (enabled) observe(TrackInsightSourcePolicy.fromStorage(source)) else flowOf(disabled)
}.catch { error ->
    // 情绪只是统计的补充，读取失败时收起卡片，不影响其余统计
    NPLogger.w("PlaybackStatsMood", "Failed to read mood records", error)
    emit(disabled)
}

/** 某种情绪里收听最多的几首歌，收听时长只算所选时段。 */
@Composable
internal fun rememberMoodTracks(
    tracks: List<MoodTrackListening>,
    stats: PlaybackStatsRepository = AppContainer.playbackStatsRepo
): State<List<TrackStat>> = produceState(emptyList(), tracks, stats) {
    value = try {
        tracks.mapNotNull { listened ->
            stats.getStatForTrack(listened.identityKey)?.copy(totalListenMs = listened.listenMs)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w("PlaybackStatsMood", "Failed to read mood tracks", error)
        emptyList()
    }
}
