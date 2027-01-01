package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.lyricFingerprint
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

internal enum class LyricPreparation {
    /** 播放时打开歌词就有 */
    READY,

    /** 没有歌词，歌词用不着对齐，或者和歌声对不上 */
    NOT_NEEDED,

    /** 模型没装好，取不到音频，一直没轮到解码器，或者内存不够没算出来；以后还要再试 */
    UNAVAILABLE
}

/**
 * 给没在播放的歌提前算好逐字时间，播放时由 [LyricAligner] 直接读
 *
 * 和正在播放的歌共用模型。播放页一要用就让出来，等它算完再从头听这一首
 */
internal class LyricPreparer(
    private val aligner: LyricAligner,
    private val store: LyricAlignmentStore,
    private val assets: Flow<LyricAlignAssets?>,
    private val alwaysCalibrate: Flow<Boolean>
) {
    /** 正在播放的歌等着用模型 */
    private class GivenWay : Exception()

    /**
     * [identity] 是播放时用来找结果的音频或录音；[audio] 到真的要听时才取
     *
     * @throws IOException 这份音频读不了，或者模型文件有问题
     */
    suspend fun prepare(
        identity: String,
        entries: List<LyricEntry>,
        alongside: ((sampleRate: Int) -> PcmConsumer<*>)? = null,
        audio: suspend () -> TrackAudio?
    ): LyricPreparation {
        // 刚启动时还没查清楚有没有装好，等一会儿就有结果
        val installed = withTimeoutOrNull(ASSETS_WAIT_MS) { assets.firstOrNull() } ?: return LyricPreparation.UNAVAILABLE
        if (entries.isEmpty() || !usesAlignment(entries)) return LyricPreparation.NOT_NEEDED
        val key = alignmentKey(identity, lyricFingerprint(entries), installed.version)
        store.read(key)?.let { return it.preparation }
        val plan = aligner.borrow { it.plan(entries, installed) } ?: return LyricPreparation.NOT_NEEDED
        // 借到模型之前就取好，下载时不占着它
        val ready = audio() ?: return LyricPreparation.UNAVAILABLE
        return listen(ready, installed, plan, key, alongside)?.preparation ?: LyricPreparation.UNAVAILABLE
    }

    /** 除了模型和算法，还有什么变了就要重新看一遍：结果被清空过，或者自带逐字时间的歌词也要对了 */
    suspend fun revision(): String = "${store.batch()} ${alwaysCalibrate.first()}"

    /** 结果存满时删到了哪一天，从 1970 年算起；没有删过时为空 */
    fun evictedUntilDay(): Long? = store.evictedUntilMs().takeIf { it > 0L }
        ?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay() }

    /** 自带逐字时间的歌词，只有打开了始终校准才会换掉 */
    private suspend fun usesAlignment(entries: List<LyricEntry>): Boolean =
        entries.all { it.words.isNullOrEmpty() } || alwaysCalibrate.first()

    private suspend fun listen(
        audio: TrackAudio,
        installed: LyricAlignAssets,
        plan: LyricAlignPlan,
        key: String,
        alongside: ((sampleRate: Int) -> PcmConsumer<*>)?
    ): StoredAlignment? {
        repeat(ATTEMPTS) {
            try {
                val found = aligner.borrow { engine ->
                    // 等的时候播放页可能已经算好，还记下了当时的偏移，不能盖掉
                    store.read(key) ?: engine.hear(audio, installed, alongside) { giveWay() }?.use { store.remember(key, it.align(plan)) }
                }
                if (found != null) return found
            } catch (_: GivenWay) {
                // 重新借用时会排在正在播放的歌后面
            }
            delay(RETRY_MS)
        }
        return null
    }

    private suspend fun giveWay() {
        // 播放页的请求和这里排在同一个线程上，先让它有机会说要用
        yield()
        if (aligner.wantedByPlayback) throw GivenWay()
    }

    private val StoredAlignment.preparation: LyricPreparation
        get() = when {
            alignment.usable -> LyricPreparation.READY
            // 一行都没有的是没算出来，不是听过以后发现对不上，见 LyricAlignmentStore.rememberUnmatched
            alignment.lines.isEmpty() -> LyricPreparation.UNAVAILABLE
            else -> LyricPreparation.NOT_NEEDED
        }

    internal companion object {
        private const val ASSETS_WAIT_MS = 5_000L
        const val ATTEMPTS = 6
        const val RETRY_MS = 5_000L
    }
}
