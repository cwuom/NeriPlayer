package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightRevision
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.coversAudio
import moe.ouom.neriplayer.data.stats.insight.InsightAnswer
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord
import moe.ouom.neriplayer.platform.netease.insight.NeteaseMoodTags

/**
 * 向平台询问高潮与情绪。
 *
 * 两项各自成败：一项失败不影响另一项落库，失败的那项不留记录，下次播放再问。
 */
internal class PlatformInsightLookup(private val port: PlatformInsightPort) {
    /**
     * 用户更换或清除匹配后，旧曲目的结论不再属于这首歌。
     *
     * [matchChanged] 表示刚才对应着另一首曲目。光看记录分不出“清除了匹配”和“从来没有匹配过”；
     * 还没问过平台、没有记录时也要记一笔，不然旧匹配的情绪会从其他设备同步回来。
     */
    suspend fun discardRematched(key: String, song: SongItem, matchChanged: Boolean = false) {
        val stored = port.find(key, InsightSource.Netease)
        val subject = port.platformSubject(song)
        val outdated = if (stored == null) matchChanged else stored.subject != subject
        val neverMatched = subject == null && !matchChanged && stored?.isBorrowed == true
        if (outdated && !neverMatched) port.rematch(key, subject)
    }

    /** 其他设备匹配过、同步来的情绪。这台设备没有匹配这首歌，也就谈不上换了匹配 */
    private val TrackInsightRecord.isBorrowed get() = mood != null && chorus == null && audioMs == null

    /** 补问缺少的部分；没有对应曲目时什么也不做。 */
    suspend fun refresh(key: String, song: SongItem, wanted: InsightParts) {
        val subject = port.platformSubject(song) ?: return
        val stored = port.find(key, InsightSource.Netease)
        if (stored != null && stored.revision > REVISION) return
        val known = stored?.takeIf { it.isCurrentFor(song) }
        val needed = InsightParts(
            chorus = wanted.chorus && needs(known, known?.chorus, known?.chorus?.value == null),
            mood = wanted.mood && needsMood(known)
        )
        if (!needed.any) return
        val resolved = ask(key) { port.resolvePlatformSong(song) } ?: return
        // 歌曲时长未知时无从核对版本，不能记成平台没有
        if (resolved.value == null && song.durationMs <= 0L) return
        val chorus = if (needed.chorus) ask(key) { resolved.value?.let { port.platformChorus(it) } } else null
        val mood = if (needed.mood) ask(key) { resolved.value?.let { port.platformMood(it) } } else null
        if (chorus == null && mood == null) return
        port.save(
            key, TrackInsightRecord(
                source = InsightSource.Netease,
                chorus = chorus,
                mood = mood,
                subject = subject,
                audioMs = song.durationMs.takeIf { it > 0L },
                revision = if (mood == null && known != null) known.revision else REVISION,
                updatedAt = port.nowMs()
            )
        )
    }

    /** 版本是按歌曲当时的时长核对的，时长变了就要重新核对，之前的“版本不符”不再算数。 */
    private fun TrackInsightRecord.isCurrentFor(song: SongItem): Boolean =
        revision >= 1 && source.coversAudio(audioMs, song.durationMs)

    // 旧记录混存了曲风和场景，且丢失了标签原始顺序，只在新词典命中时重新查询百科
    private fun needsMood(known: TrackInsightRecord?): Boolean {
        val value = known?.mood?.value
        if (known?.revision == 1 && NeteaseMoodTags.containsMood(value?.tags.orEmpty())) return true
        return needs(known, known?.mood, value?.moods.isNullOrEmpty())
    }

    /** 空答案过了有效期才重新询问，平台可能后来补录。 */
    private fun needs(known: TrackInsightRecord?, answer: InsightAnswer<*>?, empty: Boolean): Boolean =
        known == null || answer == null || empty && port.nowMs() - known.updatedAt > EMPTY_ANSWER_TTL_MS

    /** 返回 null 表示没问到。 */
    private suspend fun <T> ask(key: String, request: suspend () -> T?): InsightAnswer<T>? = try {
        InsightAnswer(request())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w("TrackInsight", "平台高潮与情绪查询失败: $key", error)
        null
    }

    internal companion object {
        const val REVISION = InsightRevision.NETEASE
        const val EMPTY_ANSWER_TTL_MS = TrackInsightRecord.EMPTY_ANSWER_TTL_MS
    }
}
