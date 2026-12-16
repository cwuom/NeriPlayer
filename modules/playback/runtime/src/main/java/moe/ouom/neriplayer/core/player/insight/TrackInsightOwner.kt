package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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

/** 用户对高潮与情绪识别的选择。 */
internal data class TrackInsightPreferences(val parts: InsightParts, val source: InsightSource)

/**
 * 为当前歌曲补齐高潮与情绪记录。
 *
 * 平台查询与本地分析同时进行，互不等待；两份结论在读取时合成。切歌立刻取消，
 * 没有连续播放满 [SETTLE_MS] 的歌不产生任何请求。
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
        platform.discardRematched(key, song)
        val online = preferences.source == InsightSource.Netease
        coroutineScope {
            if (online) launch { platform.refresh(key, song, preferences.parts) }
            local.refresh(key, song, preferences.parts, allowNetworkLyrics = online) { awaitAudio(song) }
        }
    }

    /** 恢复队列、暂停和加载失败时当前歌曲也有值，只有连续播放才说明真的在听。 */
    private suspend fun awaitSteadyPlayback() {
        while (true) {
            port.isPlaying.first { it }
            if (withTimeoutOrNull(SETTLE_MS) { port.isPlaying.first { !it } } == null) return
        }
    }

    /** 播放器自己会把整首歌缓存下来，这里只等它完成；暂停时不轮询，切歌时随外层一起取消。 */
    private suspend fun awaitAudio(song: SongItem): TrackAudio {
        while (true) {
            port.isPlaying.first { it }
            if (!port.shouldDeferAnalysis()) port.currentAudio(song)?.let { return it }
            delay(AUDIO_POLL_MS)
        }
    }

    internal companion object {
        const val SETTLE_MS = 2_500L
        const val AUDIO_POLL_MS = 6_000L
    }
}
