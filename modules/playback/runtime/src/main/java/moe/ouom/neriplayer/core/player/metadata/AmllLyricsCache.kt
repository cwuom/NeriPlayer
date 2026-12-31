package moe.ouom.neriplayer.core.player.metadata

import android.os.SystemClock
import androidx.collection.LruCache
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.parseEmbeddedPhoneticLyrics
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsResolver

/** [hasFailed] 时是没读到，不是词库里没有 */
private class Miss(val atMs: Long, val hasFailed: Boolean)

private const val MAX_SONGS = 40
private val MISS_LIFETIME_MS = TimeUnit.MINUTES.toMillis(5)

/** 某首歌在 AMLL 词库里的逐词歌词，以及歌词里自带的注音 */
internal data class AmllSongLyrics(val lyrics: List<LyricEntry>, val romanized: List<LyricEntry>)

/**
 * 找到的歌词一直留着；没找到的只记几分钟。
 * 查询失败和词库里确实没有，拿到的都是空结果，长期记住的话，断一次网这首歌到重启都不会再查
 */
internal class AmllLyricsCache(private val elapsedMs: () -> Long = SystemClock::elapsedRealtime) {
    private val found = LruCache<String, AmllSongLyrics>(MAX_SONGS)
    private val misses = LruCache<String, Miss>(MAX_SONGS)

    fun cached(song: SongItem, requireDurationMatch: Boolean): AmllSongLyrics? =
        found[key(song, requireDurationMatch)]

    suspend fun load(
        song: SongItem,
        repository: AmllLyricsRepository,
        requireDurationMatch: Boolean
    ): List<LyricEntry> {
        val key = key(song, requireDurationMatch)
        found[key]?.let { cached ->
            NPLogger.d("NERI-PlayerManager", "Using cached AMLL lyrics for '${song.name}'")
            return cached.lyrics
        }
        misses[key]?.takeIf { elapsedMs() - it.atMs < MISS_LIFETIME_MS }?.let { miss ->
            return if (miss.hasFailed) LyricLoadFailure.note(instead = emptyList()) else emptyList()
        }
        val lookup = LyricLoadFailure.attempt {
            AmllLyricsResolver.loadRawByMetadata(
                trackName = song.name,
                artistName = song.artist,
                durationMs = song.durationMs,
                amllTtmlClient = repository,
                requireDurationMatch = requireDurationMatch
            )
        }
        val resolved = lookup.result
        if (resolved == null || resolved.entries.isEmpty()) {
            misses.put(key, Miss(elapsedMs(), lookup.hasFailed))
            return emptyList()
        }
        found.put(key, AmllSongLyrics(resolved.entries, parseEmbeddedPhoneticLyrics(resolved.rawLyrics)))
        return resolved.entries
    }

    fun forget(song: SongItem, requireDurationMatch: Boolean) {
        val key = key(song, requireDurationMatch)
        found.remove(key)
        misses.remove(key)
    }

    fun clear() {
        found.evictAll()
        misses.evictAll()
    }

    private fun key(song: SongItem, requireDurationMatch: Boolean): String =
        "${song.stableKey()}|${song.name}|${song.artist}|${song.durationMs}|durationMatch=$requireDurationMatch"
}
