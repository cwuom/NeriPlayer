package moe.ouom.neriplayer.core.player.lifecycle.quality

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource

private const val TAG = "NERI-PlayerCache"

/** 避开启动和起播最忙的时候 */
internal const val CLEANUP_START_DELAY_MS = 2L * 60L * 1000L
internal const val CLEANUP_PAUSE_MS = 60L * 1000L
internal const val CLEANUP_PAUSE_WHILE_PLAYING_MS = 5L * 60L * 1000L
internal const val CLEANUP_RECHECK_MS = 60L * 60L * 1000L
internal const val CLEANUP_BATCH = 3
internal const val CLEANUP_BATCH_WHILE_PLAYING = 1

/** [hasMore] 为真时还有没清完的，过一会儿再来 */
internal data class IdleAudioRemoval(val removed: Int, val freedBytes: Long, val hasMore: Boolean) {
    companion object {
        val NOTHING = IdleAudioRemoval(removed = 0, freedBytes = 0L, hasMore = false)
    }
}

/**
 * 某个平台的音质 14 天没变过，说明其他音质的在线播放缓存用不上了，在后台慢慢清掉。
 *
 * 每次只清几首、隔一会儿再清，正在听歌时一次只清一首，避免一口气删几百个文件抢磁盘；
 * 中途改了音质就停手，从改的那一刻重新计时。下载的歌不在这份缓存里，不受影响
 */
internal class OtherQualityCacheCleanup(
    private val chosenQualities: () -> Flow<Map<PlaybackAudioSource, Set<String>>>,
    private val holdStore: () -> QualityHoldStore,
    private val removeIdleAudio: suspend (limit: Int, isExpired: (String) -> Boolean) -> IdleAudioRemoval,
    private val isPlaying: () -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            chosenQualities().distinctUntilChanged().collectLatest { chosen ->
                val holds = recordHolds(chosen)
                delay(CLEANUP_START_DELAY_MS)
                while (true) {
                    val hasMore = cleanBatch(holds)
                    delay(pauseAfter(hasMore))
                }
            }
        }
    }

    private fun recordHolds(chosen: Map<PlaybackAudioSource, Set<String>>): Map<PlaybackAudioSource, QualityHold> {
        val store = holdStore()
        return chosen.mapValues { (source, qualities) ->
            val previous = store.load(source)
            previous.advance(qualities, nowMs()).also { if (it != previous) store.save(source, it) }
        }
    }

    private suspend fun cleanBatch(holds: Map<PlaybackAudioSource, QualityHold>): Boolean {
        val expired = holds.filterValues { it.isExpired(nowMs()) }
        if (expired.isEmpty()) return false
        return try {
            val removal = removeIdleAudio(if (isPlaying()) CLEANUP_BATCH_WHILE_PLAYING else CLEANUP_BATCH) { key ->
                parseQualityCacheKey(key)?.let { parsed ->
                    expired[parsed.source]?.let { hold -> parsed.quality !in hold.qualities }
                } == true
            }
            if (removal.removed > 0) {
                NPLogger.i(TAG, "other quality audio expired: removed=${removal.removed}, freed=${removal.freedBytes}B, more=${removal.hasMore}")
            }
            removal.hasMore
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "other quality cleanup failed; retrying later", error)
            false
        }
    }

    private fun pauseAfter(hasMore: Boolean): Long = when {
        !hasMore -> CLEANUP_RECHECK_MS
        isPlaying() -> CLEANUP_PAUSE_WHILE_PLAYING_MS
        else -> CLEANUP_PAUSE_MS
    }
}
