package moe.ouom.neriplayer.core.player.metadata

import android.app.Application
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.lyrics.parser.parseEmbeddedPhoneticLyrics
import moe.ouom.neriplayer.lyrics.parser.resolveStoredLyricText
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

internal data class ServerLyricsResult(
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry> = emptyList(),
    val romanizedLyrics: List<LyricEntry> = emptyList(),
    val matchedOnline: Boolean = false,
    val neteaseSongId: Long? = null,
    val matchedSource: EditableLyricMatchSource? = null
)

/** Reuse the local-song matcher; keep all tracks from the same accepted candidate together. */
internal class ServerLyricsResolver(private val clockNanos: () -> Long = System::nanoTime) {
    private data class Key(
        val identity: String, val title: String, val artist: String, val album: String,
        val durationMs: Long, val wordTimed: Boolean, val generation: Long, val profileRevision: Long?
    )
    private data class Entry(val result: ServerLyricsResult, val savedAt: Long)
    private val cache = LinkedHashMap<Key, Entry>(16, .75f, true)

    fun clear() = synchronized(cache) { cache.clear() }

    fun peekMatchedSource(
        song: SongItem,
        preferWordTimed: Boolean,
        cacheGeneration: Long,
        profileRevision: Long?
    ): EditableLyricMatchSource? {
        val key = Key(song.stableKey(), song.name, song.artist, song.album, song.durationMs,
            preferWordTimed, cacheGeneration, profileRevision)
        return synchronized(cache) { cache[key]?.result?.matchedSource }
    }

    suspend fun resolve(
        song: SongItem,
        preferWordTimed: Boolean,
        cacheGeneration: Long,
        profileRevision: Long?,
        catalogLyrics: suspend () -> ServerLyricsResult,
        matchLyrics: suspend (EditableLyricMatchRequest) -> List<RankedEditableLyricMatch>,
        reuseExpiredEntry: Boolean = false
    ): ServerLyricsResult {
        val key = Key(song.stableKey(), song.name, song.artist, song.album, song.durationMs,
            preferWordTimed, cacheGeneration, profileRevision)
        synchronized(cache) {
            cache[key]?.takeIf {
                reuseExpiredEntry || it.result.isHit && isFresh(it, clockNanos())
            }?.let { return it.result }
        }
        var serverFailure: Exception? = null
        val original = try {
            catalogLyrics()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            serverFailure = error
            NPLogger.fallback(TAG, "server lyrics request failed, try online match: id=${song.id}, song=${song.name}", error)
            ServerLyricsResult(emptyList())
        }
        val result = if (original.lyrics.any { it.text.isNotBlank() }) {
            original
        } else {
            val online = match(song, preferWordTimed, matchLyrics)
            if (online?.matchedOnline != true) serverFailure?.let { throw it }
            // 匹配器会把来源异常吞成空结果，未命中可能只是暂时失败：原文查询不复用它，只供翻译、音译避免重复搜索
            online ?: return ServerLyricsResult(emptyList())
        }
        currentCoroutineContext().ensureActive()
        synchronized(cache) {
            val now = clockNanos()
            cache[key]?.takeIf { it.result.isHit && isFresh(it, now) }?.let { return it.result }
            cache[key] = Entry(result, now)
            while (cache.size > 40) cache.remove(cache.keys.first())
        }
        return result
    }

    private fun isFresh(entry: Entry, now: Long) = now - entry.savedAt in 0 until 60_000_000_000L

    private val ServerLyricsResult.isHit get() = lyrics.isNotEmpty()

    private suspend fun match(
        song: SongItem,
        preferWordTimed: Boolean,
        loader: suspend (EditableLyricMatchRequest) -> List<RankedEditableLyricMatch>
    ): ServerLyricsResult? {
        val miss = ServerLyricsResult(emptyList())
        // Automatic attachment requires enough identity information; the editor still permits manual search.
        if (song.durationMs <= 0 || song.name.isBlank() || song.artist.isBlank()) return miss
        val request = EditableLyricMatchRequest(
            keyword = listOf(song.name, song.artist).joinToString(" "),
            trackName = song.name, artistName = song.artist, albumName = song.album,
            durationMs = song.durationMs, preferWordTimed = preferWordTimed,
            sources = setOf(EditableLyricMatchSource.CLOUD_MUSIC, EditableLyricMatchSource.QQ_MUSIC,
                EditableLyricMatchSource.KUGOU, EditableLyricMatchSource.LRCLIB)
        )
        val candidates = try {
            loader(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "online lyrics match failed: id=${song.id}, song=${song.name}", error)
            return LyricLoadFailure.note(instead = null)
        }
        val accepted = PlayerLyricsProvider.selectFirstUsableAutomaticExternalLyrics(
            expectedDurationMs = song.durationMs,
            expectedTitle = song.name,
            expectedArtist = song.artist,
            matches = candidates.filter { it.confidence == EditableLyricMatchConfidence.HIGH &&
                it.timelineFit != EditableLyricTimelineFit.OVERFLOWS }
        ) ?: return miss
        return ServerLyricsResult(accepted.lyrics, accepted.translatedLyrics, accepted.romanizedLyrics,
            matchedOnline = true, neteaseSongId = accepted.neteaseSongId, matchedSource = accepted.source)
    }
}

private const val TAG = "NERI-ServerLyrics"

private val sharedServerLyricsResolver = ServerLyricsResolver()

internal fun clearServerLyricsCache() = sharedServerLyricsResolver.clear()

fun peekResolvedServerLyricSource(
    song: SongItem,
    preferWordTimed: Boolean
): LyricSourcePreference? {
    if (!song.isServerSong() || song.hasStoredOriginalLyric()) return null
    val repository = runCatching { PlayerDependencies.repositories.subsonicRepository }.getOrNull() ?: return null
    val ref = ServerSongRef.from(song) ?: return null
    val revision = repository.accounts.profile(ref.profileId)?.revision
    val source = sharedServerLyricsResolver.peekMatchedSource(
        song = song,
        preferWordTimed = preferWordTimed,
        cacheGeneration = PlayerLyricsProvider.currentLyricsCacheGeneration(),
        profileRevision = revision
    ) ?: return null
    // 回退之后才下载完成时，显示的是下载原文，缓存里的来源已不属于它
    if (song.overridingOriginalLyric(PlayerDependencies.applicationContext) != null) return null
    return source.toLyricSourcePreference()
}

private fun EditableLyricMatchSource.toLyricSourcePreference(): LyricSourcePreference? = when (this) {
    EditableLyricMatchSource.CLOUD_MUSIC -> LyricSourcePreference.CloudMusic
    EditableLyricMatchSource.QQ_MUSIC -> LyricSourcePreference.QqMusic
    EditableLyricMatchSource.KUGOU -> LyricSourcePreference.Kugou
    EditableLyricMatchSource.LRCLIB -> LyricSourcePreference.LrcLib
    EditableLyricMatchSource.AMLL_TTML -> LyricSourcePreference.AmllTtml
    EditableLyricMatchSource.YOUTUBE_MUSIC -> null
}

internal suspend fun resolveServerLyrics(
    song: SongItem,
    preferWordTimed: Boolean,
    matcher: EditableLyricsMatcher,
    reuseExpiredEntry: Boolean = false
): ServerLyricsResult {
    val repository = PlayerDependencies.repositories.subsonicRepository
    repository?.accounts?.load()
    val ref = ServerSongRef.from(song)
    return sharedServerLyricsResolver.resolve(
        song,
        preferWordTimed,
        PlayerLyricsProvider.currentLyricsCacheGeneration(),
        ref?.let { repository?.accounts?.profile(it.profileId)?.revision },
        catalogLyrics = { loadExternalCatalogLyrics(song) },
        matchLyrics = matcher::matchLyrics,
        reuseExpiredEntry = reuseExpiredEntry
    )
}

/** 原文已手动保存或清空时，在线候选的翻译/音译与它对不上，不再自动补配 */
private fun SongItem.hasStoredOriginalLyric(): Boolean =
    resolveStoredLyricText(matchedLyric, originalLyric) != null

/** 与 getLyrics 的取用顺序一致：已存原文优先，其次是下载的原文文件 */
private fun SongItem.overridingOriginalLyric(application: Application): String? =
    resolveStoredLyricText(matchedLyric, originalLyric)
        ?: PlayerDependencies.downloads.getLyricContent(application, this)

internal suspend fun resolveServerTranslatedLyrics(
    song: SongItem,
    application: Application,
    preferWordTimed: Boolean,
    matcher: EditableLyricsMatcher
): List<LyricEntry> {
    if (song.overridingOriginalLyric(application) != null) return emptyList()
    return try {
        resolveServerLyrics(song, preferWordTimed, matcher, reuseExpiredEntry = true).translatedLyrics
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.fallback(TAG, "translated lyrics unavailable: id=${song.id}, song=${song.name}", error)
        emptyList()
    }
}

internal suspend fun resolveServerRomanizedLyrics(
    song: SongItem,
    application: Application,
    preferWordTimed: Boolean,
    matcher: EditableLyricsMatcher,
    neteaseClient: NeteaseClient,
    neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
): List<LyricEntry> {
    val overridingOriginal = song.overridingOriginalLyric(application)
    if (overridingOriginal != null) return parseEmbeddedPhoneticLyrics(overridingOriginal)
    val resolved = try {
        resolveServerLyrics(song, preferWordTimed, matcher, reuseExpiredEntry = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.fallback(TAG, "romanized lyrics unavailable: id=${song.id}, song=${song.name}", error)
        return emptyList()
    }
    if (resolved.romanizedLyrics.isNotEmpty() || !resolved.matchedOnline) {
        return resolved.romanizedLyrics
    }
    return loadNeteaseRomanizedFallback(
        song,
        preferWordTimed,
        matcher,
        neteaseClient,
        neteaseLyricsCache,
        resolved.neteaseSongId
    )
}
