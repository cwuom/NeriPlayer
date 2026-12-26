package moe.ouom.neriplayer.platform.search.lyrics

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.lyrics.search.findLyricExcerpt
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import moe.ouom.neriplayer.platform.completion.readVideoTitle
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource
import moe.ouom.neriplayer.platform.playlistimport.match.compact
import moe.ouom.neriplayer.platform.playlistimport.match.importArtistSimilarity
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleWithoutNotes
import moe.ouom.neriplayer.platform.playlistimport.match.splitImportArtists

/**
 * [sameSong] 为 false 时只有歌名对得上，可能是另一个版本，也可能碰巧同名；[excerpt] 为空表示它的歌词没有核对过。
 * [proven] 表示平台用歌词证明了就是这首歌，但曲库里的可能是它的现场、伴奏或视频
 */
data class LyricSongMatch(val excerpt: LyricExcerpt?, val sameSong: Boolean, val proven: Boolean = excerpt != null)

/**
 * 判断曲库里的歌是不是平台按歌词搜到的那几首
 *
 * 曲库可能有上万首，先用便宜的歌名比较排除绝大多数，剩下的才比歌手。
 * [earlier] 是前一个平台的结果。它用歌词证明过的歌名，这个平台又给出来时值得留下，
 * 但不算歌词对上了：同名的可能是另一首歌
 */
class LyricSongMatcher(candidates: List<LyricSongCandidate>, key: String, earlier: LyricSongMatcher? = null) {
    private val found = targetsOf(candidates, key)
    private val confirmed = found.filter { it.excerpt != null }
    private val provenTitles: Set<String> = confirmed.mapTo(HashSet()) { it.titleKey } + earlier?.provenTitles.orEmpty()
    private val targets = relevant()

    /** 歌词里确实有这句话的第一首歌，曲库里没有时可以告诉用户它叫什么 */
    val proven: LyricSongCandidate? = confirmed.firstOrNull()?.candidate ?: earlier?.proven
    val isEmpty: Boolean get() = targets.isEmpty()

    /** 平台给了歌词、里面却没有这句话的歌。它们的原版对上了，也不能算它们对上 */
    private val otherLyrics: Set<Long?> = otherLyricsIn(found)
    private val targetsById = byNeteaseId(targets)
    val neteaseIds: Set<Long> = targetsById.keys
    val titles: Set<String> = targets.mapTo(LinkedHashSet()) { it.candidate.title }

    /** 只有编号就是平台证明的那首，才带上那句歌词。靠歌名和歌手找到的可能是别的版本，歌词不一定一样，要说明没有核对过 */
    fun match(song: SongItem, neteaseId: Long? = NeteaseTrackInsightSource.subjectOf(song)): LyricSongMatch? {
        val known = neteaseId?.let(targetsById::get)
        if (known?.excerpt != null) return LyricSongMatch(known.excerpt, sameSong = true)
        return matchByName(song, known, hasOtherLyrics = neteaseId in otherLyrics)
    }

    private fun matchByName(song: SongItem, known: Target?, hasOtherLyrics: Boolean): LyricSongMatch? {
        val names = listOfNotNull(song.name, song.customName, song.originalName).distinct()
        val keys = names.map(::compactKey)
        val near = targetsNamedIn(keys)
        val same = near.find { !hasOtherLyrics && it.isSameSong(song, names, keys) } ?: known
        return when {
            same != null -> LyricSongMatch(excerpt = null, sameSong = true, proven = isProven(same))
            shareTitle(near, names) -> LyricSongMatch(excerpt = null, sameSong = false)
            else -> null
        }
    }

    /** 平台没给歌词的编号，看它在平台上的歌名和歌手是不是一首证明过的歌；本机的文件可能没写歌手 */
    private fun isProven(target: Target): Boolean =
        target.excerpt != null || confirmed.any { it.titleKey == target.titleKey && it.hasArtist(target.candidate.artist) }

    private fun targetsNamedIn(keys: List<String>): List<Target> = targets.filter { target -> keys.any(target::isNamedIn) }

    /**
     * 平台也会给出只是用词相近的歌。哪个平台都证明不了时，看排在前面的几首；
     * 有歌词能证明的就看这些，给了歌词却对不上的不要，没给歌词的只留歌名证明过的和最前面的
     */
    private fun relevant(): List<Target> {
        if (provenTitles.isEmpty()) return found.take(UNPROVEN_LIMIT)
        val (sameTitle, others) = found.filter { it.candidate.lines.isEmpty() }.partition { it.titleKey in provenTitles }
        return confirmed + sameTitle + others.take(UNCHECKED_LIMIT)
    }

    private class Target(val candidate: LyricSongCandidate, val excerpt: LyricExcerpt?) {
        val titleKey = compactKey(importTitleCore(candidate.title))

        /** [importTitleCore] 把「演唱会」「现场」写成 live，没有经过它的歌名要用原来的写法比 */
        private val spellings = setOf(titleKey, compactKey(importTitleWithoutNotes(candidate.title))).filter { it.isNotEmpty() }
        private val artistKeys = splitImportArtists(candidate.artist).map(::compactKey).filter { it.length >= 2 }

        /** 先筛一遍用的便宜比较，对上了也不一定是这首 */
        fun isNamedIn(nameKey: String): Boolean = spellings.any { it in nameKey }

        fun hasTitle(names: List<String>): Boolean = names.any { compactKey(importTitleCore(it)) == titleKey }

        fun isSameSong(song: SongItem, names: List<String>, keys: List<String>): Boolean =
            hasTitle(names) && isBySinger(song) || isVideoOf(names, keys)

        private fun isBySinger(song: SongItem): Boolean =
            listOfNotNull(song.artist, song.customArtist, song.originalArtist).any(::hasArtist)

        fun hasArtist(artist: String): Boolean = artist.isNotBlank() && importArtistSimilarity(candidate.artist, artist) >= ARTIST_MATCH

        /** 视频标题里同时写着歌名和歌手。歌名要占一段的大半，「晴天娃娃」不是「晴天」，长标题里的 me 也不是那首 ME! */
        private fun isVideoOf(names: List<String>, keys: List<String>): Boolean {
            if (titleKey.length < 2 || keys.none { name -> artistKeys.any { it in name } }) return false
            return names.any { name ->
                val video = readVideoTitle(name, uploader = "")
                video.names(candidate.title) && video.mostlyIs(importTitleCore(candidate.title).compact()) &&
                    splitImportArtists(candidate.artist).any(video::mentionsSinger)
            }
        }
    }

    private companion object {
        const val UNPROVEN_LIMIT = 10
        const val UNCHECKED_LIMIT = 3
        const val ARTIST_MATCH = 0.75

        fun targetsOf(candidates: List<LyricSongCandidate>, key: String): List<Target> =
            candidates.map { Target(it, findLyricExcerpt(it.lines, key)) }.filter { it.titleKey.isNotEmpty() }

        fun otherLyricsIn(found: List<Target>): Set<Long?> = found
            .filter { it.excerpt == null && it.candidate.lines.isNotEmpty() }.mapNotNullTo(HashSet()) { it.candidate.neteaseId }

        fun shareTitle(near: List<Target>, names: List<String>): Boolean = near.any { it.excerpt != null && it.hasTitle(names) }

        fun byNeteaseId(targets: List<Target>): Map<Long, Target> =
            targets.mapNotNull { target -> target.candidate.neteaseId?.let { it to target } }.toMap()
    }
}

/** [importTitleCore] 把 & 写成 and，没有经过它的名字也要一样，否则 Rock & Roll 对不上自己 */
private fun compactKey(text: String): String = lyricSearchKey(text.replace("&", " and ").replace("＆", " and ")).replace(" ", "")
