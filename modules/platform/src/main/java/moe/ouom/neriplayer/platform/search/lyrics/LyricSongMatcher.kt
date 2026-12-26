package moe.ouom.neriplayer.platform.search.lyrics

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.lyrics.search.findLyricExcerpt
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource
import moe.ouom.neriplayer.platform.playlistimport.match.importArtistSimilarity
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.splitImportArtists

/** [sameSong] 为 false 时只有歌名对得上，可能是别人唱的版本，也可能碰巧同名 */
data class LyricSongMatch(val excerpt: LyricExcerpt?, val sameSong: Boolean)

/**
 * 判断曲库里的歌是不是平台按歌词搜到的那几首
 *
 * 曲库可能有上万首，先用便宜的歌名比较排除绝大多数，剩下的才比歌手
 */
class LyricSongMatcher(candidates: List<LyricSongCandidate>, key: String) {
    private val targets = relevant(candidates.map { Target(it, findLyricExcerpt(it.lines, key)) })

    /** 歌词里确实有这句话的第一首歌，曲库里没有时可以告诉用户它叫什么 */
    val proven: LyricSongCandidate? = targets.firstOrNull { it.excerpt != null }?.candidate
    val isEmpty: Boolean get() = targets.isEmpty()

    private val targetsById = targets.filter { it.candidate.neteaseId != null }.associateBy { it.candidate.neteaseId }
    val neteaseIds: Set<Long> = targetsById.keys.filterNotNull().toSet()
    val titles: Set<String> = targets.mapTo(LinkedHashSet()) { it.candidate.title }

    fun match(song: SongItem): LyricSongMatch? {
        val names = listOfNotNull(song.name, song.customName, song.originalName).distinct()
        val keys = names.map(::compactKey)
        val near = targets.filter { target -> keys.any { target.titleKey in it } }
        val same = NeteaseTrackInsightSource.subjectOf(song)?.let(targetsById::get) ?: near.firstOrNull { it.isSameSong(song, names, keys) }
        if (same != null) return LyricSongMatch(same.excerpt, sameSong = true)
        return near.firstOrNull { it.excerpt != null && it.hasTitle(names) }?.let { LyricSongMatch(it.excerpt, sameSong = false) }
    }

    /** 平台也会给出只是用词相近的歌。有歌词能证明的就只看这些，都证明不了时才看排在前面的几首 */
    private fun relevant(found: List<Target>): List<Target> {
        val usable = found.filter { it.titleKey.isNotEmpty() }
        return usable.filter { it.excerpt != null }.ifEmpty { usable.take(UNPROVEN_LIMIT) }
    }

    private class Target(val candidate: LyricSongCandidate, val excerpt: LyricExcerpt?) {
        val titleKey = compactKey(importTitleCore(candidate.title))
        private val artistKeys = splitImportArtists(candidate.artist).map(::compactKey).filter { it.length >= 2 }

        fun hasTitle(names: List<String>): Boolean = names.any { compactKey(importTitleCore(it)) == titleKey }

        fun isSameSong(song: SongItem, names: List<String>, keys: List<String>): Boolean =
            hasTitle(names) && hasArtist(song) || isVideoOf(keys)

        private fun hasArtist(song: SongItem): Boolean =
            listOfNotNull(song.artist, song.customArtist, song.originalArtist).any {
                it.isNotBlank() && importArtistSimilarity(candidate.artist, it) >= ARTIST_MATCH
            }

        /** 视频标题里同时写着歌名和歌手；歌手写在别处的不算，「晴天娃娃」不是「晴天」 */
        private fun isVideoOf(keys: List<String>): Boolean = titleKey.length >= 2 &&
            keys.any { name -> artistKeys.any { it in name.replaceFirst(titleKey, "") } && titleKey in name }
    }

    private companion object {
        const val UNPROVEN_LIMIT = 10
        const val ARTIST_MATCH = 0.75
    }
}

private fun compactKey(text: String): String = lyricSearchKey(text).replace(" ", "")
