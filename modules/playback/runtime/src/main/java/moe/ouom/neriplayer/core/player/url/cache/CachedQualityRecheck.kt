@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.cache

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.url.listenTogetherQualityRank
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo

private const val QUALITY_CHECK_METADATA_KEY = "${ContentMetadata.KEY_CUSTOM_PREFIX}neriplayer_quality_check"
private const val BETTER_QUALITY_AVAILABLE = "better"
private const val RECHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

/** 让起播和预取先用网络，歌也确实在听了再问 */
private const val RECHECK_DELAY_MS = 10_000L

internal interface CachedQualityRecheckPort {
    fun cache(): Cache?
    fun ioScope(): CoroutineScope
    fun isNetworkUsable(): Boolean

    /** 空间不够时换不成，不能先把手里这份删了 */
    fun canStoreAudio(): Boolean
    fun isCurrentSong(song: SongItem): Boolean

    /** 用户现在为这首歌选的音质 */
    fun wantedQuality(song: SongItem): String

    /** 平台现在肯给的音质，只问比 [betterThan] 好的；没有更好的时为空 */
    suspend fun availableQuality(song: SongItem, betterThan: String): String?
}

/**
 * 缓存按用户选的音质命名，但当时没登录、会员过期或平台只给了低音质时，存下来的其实差一档，
 * 而命中缓存后不会再联网，之后开了会员也一直是旧音质。
 *
 * 所以放这类缓存时每天最多在后台问一次平台：问到更好的只记下来，正在放的不打断；
 * 下次联网播放再重新取流，断网时旧缓存照放
 */
internal class CachedQualityRecheck(
    private val port: CachedQualityRecheckPort,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private val runningKeys = ConcurrentHashMap.newKeySet<String>()

    /** 平台已有更好的音质，现在能联网也存得下，应当先重新取流 */
    fun hasBetterQualityOnline(cacheKey: String): Boolean =
        port.cache()?.qualityCheck(cacheKey) == BETTER_QUALITY_AVAILABLE && port.isNetworkUsable() && port.canStoreAudio()

    /** 重新取流没有得到更好的：隔天再试，不能每次播放都卡在这里 */
    fun settle(cacheKey: String) {
        port.cache()?.recordQualityCheck(cacheKey, nowMs().toString())
    }

    fun checkInBackground(song: SongItem, cacheKey: String, cached: PlaybackAudioInfo?) {
        val quality = cached?.qualityKey ?: return
        val cachedRank = listenTogetherQualityRank(cached.source, quality) ?: return
        val wantedRank = listenTogetherQualityRank(cached.source, port.wantedQuality(song)) ?: return
        if (cachedRank >= wantedRank || !isDue(cacheKey) || !runningKeys.add(cacheKey)) return
        port.ioScope().launch {
            delay(RECHECK_DELAY_MS)
            if (port.isCurrentSong(song) && port.isNetworkUsable()) check(song, cacheKey, cached, quality)
        }.invokeOnCompletion { runningKeys -= cacheKey }
    }

    private suspend fun check(song: SongItem, cacheKey: String, cached: PlaybackAudioInfo, quality: String) {
        try {
            val available = port.availableQuality(song, betterThan = quality)
            val better = (listenTogetherQualityRank(cached.source, available) ?: -1) >
                (listenTogetherQualityRank(cached.source, quality) ?: 0)
            NPLogger.d("NERI-PlayerManager", "复查降级缓存: key=$cacheKey, cached=$quality, available=$available")
            port.cache()?.recordQualityCheck(cacheKey, if (better) BETTER_QUALITY_AVAILABLE else nowMs().toString())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // 网络失败不算问过，下次播放再问
            NPLogger.d("NERI-PlayerManager", "复查降级缓存失败: key=$cacheKey, error=${error.message}")
        }
    }

    private fun isDue(cacheKey: String): Boolean {
        val checked = port.cache()?.qualityCheck(cacheKey) ?: return true
        if (checked == BETTER_QUALITY_AVAILABLE) return false
        val elapsed = nowMs() - (checked.toLongOrNull() ?: return true)
        return elapsed < 0L || elapsed >= RECHECK_INTERVAL_MS
    }
}

private fun Cache.qualityCheck(cacheKey: String): String? = runCatching {
    getContentMetadata(cacheKey).get(QUALITY_CHECK_METADATA_KEY, null as String?)
}.getOrNull()

private fun Cache.recordQualityCheck(cacheKey: String, value: String) {
    runCatching {
        // 音频已被清掉时不留只有记号的空条目
        if (getCachedSpans(cacheKey).isEmpty()) return
        applyContentMetadataMutations(cacheKey, ContentMetadataMutations().set(QUALITY_CHECK_METADATA_KEY, value))
    }.onFailure { error ->
        NPLogger.w("NERI-PlayerManager", "记录缓存音质复查结果失败: key=$cacheKey", error)
    }
}
