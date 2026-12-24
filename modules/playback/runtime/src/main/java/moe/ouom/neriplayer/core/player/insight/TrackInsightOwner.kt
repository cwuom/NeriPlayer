package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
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
        val current = song.map { Asked(it, it?.let(port::platformSubject)) }.distinctUntilChanged(Asked::isSameAs)
            .runningFold(null, ::following).filterNotNull()
        scope.launch {
            combine(current, preferences, recordings()) { asked, chosen, _ -> asked to chosen }.collectLatest { (asked, chosen) ->
                if (asked.song != null && chosen.parts.any) ensure(asked.song, chosen, asked.matchChanged)
            }
        }
    }

    /**
     * 同一首歌播到一半也可能换成另一版录音，长短变了就要重新核对和分析。
     *
     * 播放器先报告 0，之后还会小幅修正，这些都不算换了录音。
     */
    private fun recordings(): Flow<Long> = port.recordingMs
        .filter { it > 0L }
        .distinctUntilChanged { known, now -> InsightSource.Local.coversAudio(known, now) }
        .onStart { emit(0L) }

    internal suspend fun ensure(song: SongItem, preferences: TrackInsightPreferences, matchChanged: Boolean = false) {
        val key = song.stableKey()
        // 只删本机记录，不必等播放；暂停时清除匹配，统计里也要立刻不再算上旧匹配的情绪
        platform.discardRematched(key, song, matchChanged)
        awaitSteadyPlayback()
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

    private fun following(before: Asked?, now: Asked): Asked = now.also { it.matchChanged = before != null && it.leavesMatchOf(before) }

    private class Asked(val song: SongItem?, private val subject: String?) {
        /** 还是这首歌，刚才对应着平台上的一首，现在换了或者没有了 */
        var matchChanged = false

        private val key = song?.stableKey()
        private val lengthMs = song?.durationMs ?: 0L

        /**
         * 歌曲信息更新后，是否还是同一个问题。
         *
         * 更换匹配不改变歌曲身份，但平台结论要重新取；时长也可能到开播后才补上，平台要靠它核对版本。
         */
        fun isSameAs(now: Asked): Boolean =
            key == now.key && subject == now.subject && hasSameLength(now.lengthMs)

        fun leavesMatchOf(before: Asked): Boolean = key == before.key && before.subject != null && subject != before.subject

        private fun hasSameLength(now: Long): Boolean =
            if (lengthMs <= 0L) now <= 0L else InsightSource.Netease.coversAudio(lengthMs, now)
    }

    internal companion object {
        const val SETTLE_MS = 2_500L
        const val AUDIO_POLL_MS = 6_000L
    }
}
