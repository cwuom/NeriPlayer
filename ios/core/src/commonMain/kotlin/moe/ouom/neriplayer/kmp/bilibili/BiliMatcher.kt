package moe.ouom.neriplayer.kmp.bilibili

import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

/** 给放不了的网易云歌曲在哔哩哔哩找一个替代，关键词、打分和门槛都与安卓一致 */
internal class BiliMatcher(private val bili: BiliApi) {
    /** 找到过的不再搜第二遍；只在取流时用，取流本来就是一首一首来 */
    private val found = LinkedHashMap<String, Song>()

    suspend fun find(song: Song): Song? {
        found[song.key]?.let { return it }
        return try {
            lookFor(song)
        } catch (_: Unreachable) {
            null
        }
    }

    private suspend fun lookFor(song: Song): Song? {
        val seen = HashSet<String>()
        for (query in queries(song)) {
            for (candidate in search(song, "$query 无损")) {
                if (!seen.add(candidate.id)) continue
                val match = bestPart(song, candidate) ?: continue
                if (found.size >= MAX_REMEMBERED) found.remove(found.keys.first())
                found[song.key] = match
                return match
            }
        }
        return null
    }

    private suspend fun search(song: Song, query: String): List<Song> {
        val filter = durationFilter(song.durationMs)
        val songs = quietly { bili.search(query, page = 0, duration = filter).songs }.orEmpty()
            .ifEmpty { if (filter == 0) emptyList() else quietly { bili.search(query, page = 0).songs }.orEmpty() }
        return songs.sortedByDescending { score(song, it.title, it.artist, it.durationMs) }.take(MAX_CANDIDATES)
    }

    private suspend fun bestPart(song: Song, candidate: Song): Song? {
        val base = score(song, candidate.title, candidate.artist, candidate.durationMs)
        val video = quietly { bili.video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, candidate.id, candidate.title)) } ?: return null
        // 整个视频的标题对每一 P 都一样，合集标题里又常常写着好几首歌，所以自己就叫这个名字的那一 P 排在前面，时长差一点也选它
        return video.songs.map { it to base + score(song, "${it.title} ${video.ref.title}", it.artist, it.durationMs) }
            .maxWithOrNull(compareBy({ (it, score) -> if (contains(normalize(it.title), song.title)) score + NAMED_PART else score }, { (it, _) -> score(song, it.title, it.artist, it.durationMs) }))
            ?.takeIf { it.second >= MIN_SCORE }?.first
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: NeriException) {
        // 连不上时换个词再搜也一样，每次都要等到超时，歌会一直放不出来
        if (error.kind == ErrorKind.OFFLINE || error.kind == ErrorKind.TIMEOUT) throw Unreachable()
        null
    }

    private class Unreachable : Exception()

    companion object {
        private const val MAX_CANDIDATES = 6
        private const val MIN_SCORE = 70
        /** 抵得过时长差 45 秒以内的扣分，再多就不像是同一首了 */
        private const val NAMED_PART = 20
        private const val MAX_REMEMBERED = 200
        private val symbols = Regex("[^\\p{L}\\p{N}]+")

        fun queries(song: Song): List<String> = listOf("${song.title} ${song.artist}", "${song.artist} ${song.title}", song.title)
            .map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }.distinct()

        fun score(song: Song, title: String, author: String, durationMs: Long): Int {
            val text = normalize(title)
            var score = if (contains(text, song.title)) 55 else overlap(text, song.title)
            if (song.artist.isNotBlank() && (contains(text, song.artist) || contains(normalize(author), song.artist))) score += 25
            return score + durationScore(song.durationMs, durationMs)
        }

        fun durationFilter(durationMs: Long): Int = when (val seconds = durationMs / 1000) {
            0L -> 0
            else -> if (seconds < 600) 1 else if (seconds < 1800) 2 else if (seconds < 3600) 3 else 4
        }

        private fun durationScore(wanted: Long, actual: Long): Int {
            if (wanted <= 0 || actual <= 0) return 0
            val difference = abs(actual - wanted)
            return when {
                difference <= 8_000 -> 30
                difference <= 20_000 -> 22
                difference <= 45_000 -> 12
                actual > wanted * 2 -> -15
                else -> 0
            }
        }

        private fun contains(text: String, needle: String): Boolean {
            val compact = normalize(needle).replace(" ", "")
            return compact.length >= 2 && compact in text.replace(" ", "")
        }

        private fun overlap(text: String, needle: String): Int {
            val words = normalize(needle).split(' ').filter { it.length >= 2 }
            val hits = words.count { it in text }
            return if (hits == 0) 0 else if (hits == words.size) 35 else 18
        }

        private fun normalize(value: String): String = symbols.replace(value.lowercase(), " ").trim()
    }
}
