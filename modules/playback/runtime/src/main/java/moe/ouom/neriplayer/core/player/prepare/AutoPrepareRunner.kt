package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import java.security.MessageDigest

internal enum class AutoPrepareEnd {
    /** 今天的份做完了，或者没有要做的 */
    DONE,

    /** 还有没做完的，过一会儿接着来 */
    LATER
}

/** 从最可能听到的歌开始，一次做一点；不通知，也不占用用户自己排的名单 */
internal class AutoPrepareRunner(
    private val log: AutoPrepareLog,
    private val today: () -> Long,
    /** 不宜再开始下一首：时间快用完了、省电、发热，或者用户自己排的正在做 */
    private val mayStart: () -> Boolean,
    /** 手上这一首还能不能做下去：省电或发热时不能 */
    private val mayGoOn: () -> Boolean,
    private val prepare: suspend (PrepareTask) -> PrepareOutcome
) {
    /** [items] 是要做的每一项和算它的版本 */
    suspend fun run(candidates: List<SongItem>, items: Map<PrepareItem, String>): AutoPrepareEnd {
        if (items.isEmpty()) return AutoPrepareEnd.DONE
        // 看得再远会把前面算好的挤掉
        for (song in candidates.asSequence().distinctBy { it.stableKey() }.take(MAX_SONGS)) {
            val key = logKey(song.stableKey())
            val missing = log.missing(key, items, today())
            if (missing.isEmpty()) continue
            if (log.handledOn(today()) >= DAILY_SONGS) return AutoPrepareEnd.DONE
            if (!mayStart() || !handle(song, key, missing)) return AutoPrepareEnd.LATER
        }
        return AutoPrepareEnd.DONE
    }

    /** 返回能不能接着做下一首 */
    private suspend fun handle(song: SongItem, key: String, items: Map<PrepareItem, String>): Boolean {
        // 太慢的当作做不了，否则每次都卡在它这里
        val outcome = whileAllowed(mayGoOn) {
            withTimeoutOrNull(SONG_LIMIT_MS) { prepare(PrepareTask(song, items.keys)) } ?: PrepareOutcome.FAILED
        } ?: return false
        if (outcome == PrepareOutcome.NEEDS_NETWORK) return false
        val failed = outcome == PrepareOutcome.FAILED
        // 做到一半开始发热、省电，或者用户自己排的插了进来，不算这首歌做不了
        if (failed && !mayStart()) return false
        log.remember(key, items, today(), failed)
        return true
    }

    internal companion object {
        /** 每天做这么多首：不会一晚上取走太多流量，也不会让平台觉得异常 */
        const val DAILY_SONGS = 100

        /** 对齐结果最多存 10,000 首，剩下的留给用户自己排的和播放时算的 */
        const val MAX_SONGS = 8_000

        /** 系统一次只给后台任务十分钟 */
        const val START_WITHIN_MS = 5 * 60_000L
        const val SONG_LIMIT_MS = 4 * 60_000L
    }
}

/** 模型的名字里可能有空格和逗号，记录里只要能看出变没变 */
internal fun versionOf(vararg parts: Any): String = parts.joinToString("/").hashed().take(VERSION_LENGTH)

/** 记录里只要能认出是同一首，不必存歌曲的来源 */
internal fun logKey(song: String): String = song.hashed()

private fun String.hashed(): String =
    MessageDigest.getInstance("SHA-256").digest(toByteArray()).take(KEY_BYTES).joinToString("") { "%02x".format(it) }

private const val KEY_BYTES = 12
private const val VERSION_LENGTH = 8
