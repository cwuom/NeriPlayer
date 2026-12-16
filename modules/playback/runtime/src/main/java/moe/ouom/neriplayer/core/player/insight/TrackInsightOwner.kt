package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.coversAudio

/** 用户对高潮与情绪识别的选择。 */
internal data class TrackInsightPreferences(val parts: InsightParts, val source: InsightSource)

/**
 * 为当前歌曲补齐高潮与情绪记录。
 *
 * 首选来源先行，缺哪一项才动用本地分析；切歌立刻取消，没有连续播放满 [SETTLE_MS] 的歌不产生任何请求。
 * 结果只写入记录库，界面自行订阅，播放链路不等待也不感知这里的进度。
 */
internal class TrackInsightOwner(
    private val port: TrackInsightPort,
    analysisDispatcher: CoroutineDispatcher
) {
    private val platform = PlatformInsightLookup(port)
    private val local = LocalInsightAnalysis(port, analysisDispatcher)

    fun observe(scope: CoroutineScope, song: Flow<SongItem?>, preferences: Flow<TrackInsightPreferences>) {
        // 更换匹配不改变歌曲身份，但平台结论要重新取
        val current = song.distinctUntilChangedBy { it?.stableKey() to it?.let(port::platformSubject) }
        scope.launch {
            combine(current, preferences, ::Pair).collectLatest { (item, chosen) ->
                if (item != null && chosen.parts.any) ensure(item, chosen)
            }
        }
    }

    internal suspend fun ensure(song: SongItem, preferences: TrackInsightPreferences) {
        awaitSteadyPlayback()
        val key = song.stableKey()
        val wanted = preferences.parts
        platform.discardRematched(key, song)
        val online = preferences.source == InsightSource.Netease
        val known = if (online) platform.refresh(key, song, wanted) else null
        val chorusFits = InsightSource.Netease.coversAudio(known?.audioMs, port.playingDurationMs())
        val missing = InsightParts(
            chorus = wanted.chorus && (known?.chorus?.value == null || !chorusFits),
            mood = wanted.mood && known?.mood?.value?.moods.isNullOrEmpty()
        )
        if (missing.any) local.refresh(key, song, missing, allowNetworkLyrics = online)
    }

    /** 恢复队列、暂停和加载失败时当前歌曲也有值，只有连续播放才说明真的在听。 */
    private suspend fun awaitSteadyPlayback() {
        while (true) {
            port.isPlaying.first { it }
            if (withTimeoutOrNull(SETTLE_MS) { port.isPlaying.first { !it } } == null) return
        }
    }

    internal companion object {
        const val SETTLE_MS = 2_500L
    }
}
