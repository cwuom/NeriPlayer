package moe.ouom.neriplayer.ui.component.insight

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.playback.TrackInsightSourcePolicy
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource

/** 当前播放歌曲的高潮与情绪；没有结论或功能关闭时为 null。 */
val LocalTrackInsight = compositionLocalOf<TrackInsight?> { null }

/**
 * 订阅 [song] 的高潮与情绪；对应开关关闭的那一项始终为 null。
 *
 * [playingMs] 是播放器报告的时长。换了音源、录音版本不同时，对不上的高潮时间点不会出现。
 */
@Composable
internal fun rememberTrackInsight(song: SongItem?, playingMs: Long? = null): TrackInsight? {
    val trackKey = remember(song) { song?.stableKey() }
    // 更换或清除匹配不改变歌曲身份，旧匹配的结论要立即撤下
    val subject = remember(song) { song?.let(NeteaseTrackInsightSource::subjectOf)?.toString() }
    val keyed by remember(trackKey, subject, playingMs) {
        observeTrackInsight(trackKey, subject, playingMs, AppContainer.trackInsightRepo, AppContainer.settingsRepo)
    }.collectAsStateWithLifecycle(KeyedInsight(null, null, null))
    // 切歌或更换匹配后，旧流的最后一个值会多留一帧，核对后才用，避免把上一首的高潮画到这一首上
    return keyed.insight.takeIf { keyed.trackKey == trackKey && keyed.subject == subject }
}

internal data class KeyedInsight(val trackKey: String?, val subject: String?, val insight: TrackInsight?)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeTrackInsight(
    trackKey: String?,
    subject: String?,
    playingMs: Long?,
    repository: TrackInsightRepository,
    settings: SettingsRepository
): Flow<KeyedInsight> {
    if (trackKey == null) return flowOf(KeyedInsight(null, null, null))
    return combine(
        settings.settingFlow(AutoSettingsSchema.playback.trackChorusEnabled),
        settings.settingFlow(AutoSettingsSchema.playback.trackMoodEnabled),
        settings.settingFlow(AutoSettingsSchema.playback.trackInsightSource)
    ) { chorus, mood, source ->
        InsightParts(chorus, mood) to TrackInsightSourcePolicy.fromStorage(source)
    }.flatMapLatest { (parts, source) ->
        if (parts.any) repository.observe(trackKey, source, subject, playingMs).map { it.only(parts) } else flowOf(null)
    }.catch { error ->
        // 高潮与情绪只是点缀，记录库读不了时当作没有，不能连累播放页
        NPLogger.w("TrackInsight", "Failed to read track insight", error)
        emit(null)
    }.map { KeyedInsight(trackKey, subject, it) }
}

private fun TrackInsight.only(parts: InsightParts) =
    TrackInsight(chorus.takeIf { parts.chorus }, mood.takeIf { parts.mood })
