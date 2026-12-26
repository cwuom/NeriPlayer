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
import moe.ouom.neriplayer.platform.playlistimport.match.splitImportArtists

/** [sameSong] 为 false 时只有歌名对得上，可能是别人唱的版本，也可能碰巧同名 */
data class LyricSongMatch(val excerpt: LyricExcerpt?, val sameSong: Boolean)

/**
 * 判断曲库里的歌是不是平台按歌词搜到的那几首
 *
 * 曲库可能有上万首，先用便宜的歌名比较排除绝大多数，剩下的才比歌手。
 * [earlier] 是前一个平台的结果：它用歌词证明过的歌名，这个平台不给歌词也信得过
 */
class LyricSongMatcher(candidates: List<LyricSongCandidate>, key: String, earlier: LyricSongMatcher? = null) {
    private val found = candidates.map { it to findLyricExcerpt(it.lines, key) }
    private val provenLines: Map<String, LyricExcerpt> = earlier?.provenLines.orEmpty() + provenLinesIn(found)
    private val targets = relevant(found.map { (song, own) -> Target(song, own ?: borrowedLine(song)) })

    /** 歌词里确实有这句话的第一首歌，曲库里没有时可以告诉用户它叫什么 */
    val proven: LyricSongCandidate? = targets.firstOrNull { it.excerpt != null }?.candidate ?: earlier?.proven
    val isEmpty: Boolean get() = targets.isEmpty()

    private val targetsById: Map<Long, Target> = targets.mapNotNull { target -> target.candidate.neteaseId?.let { it to target } }.toMap()
    val neteaseIds: Set<Long> = targetsById.keys
    val titles: Set<String> = targets.mapTo(LinkedHashSet()) { it.candidate.title }

    fun match(song: SongItem, neteaseId: Long? = NeteaseTrackInsightSource.subjectOf(song)): LyricSongMatch? {
        val names = listOfNotNull(song.name, song.customName, song.originalName).distinct()
        val keys = names.map(::compactKey)
        val near = targets.filter { target -> keys.any { target.titleKey in it } }
        val same = neteaseId?.let(targetsById::get) ?: near.firstOrNull { it.isSameSong(song, names, keys) }
        if (same != null) return LyricSongMatch(same.excerpt, sameSong = true)
        return near.firstOrNull { it.excerpt != null && it.hasTitle(names) }?.let { LyricSongMatch(it.excerpt, sameSong = false) }
    }

    /** 自己带着歌词的以自己的为准，对不上就是另一首同名的歌 */
    private fun borrowedLine(song: LyricSongCandidate): LyricExcerpt? =
        if (song.lines.isEmpty()) provenLines[titleKeyOf(song)] else null

    /**
     * 平台也会给出只是用词相近的歌。哪个平台都证明不了时，看排在前面的几首；
     * 有歌词能证明的就看这些，给了歌词却对不上的不要，没给歌词的只留最前面的
     */
    private fun relevant(found: List<Target>): List<Target> {
        val usable = found.filter { it.titleKey.isNotEmpty() }
        if (provenLines.isEmpty()) return usable.take(UNPROVEN_LIMIT)
        val (proven, others) = usable.partition { it.excerpt != null }
        return proven + others.filter { it.candidate.lines.isEmpty() }.take(UNCHECKED_LIMIT)
    }

    private class Target(val candidate: LyricSongCandidate, val excerpt: LyricExcerpt?) {
        val titleKey = titleKeyOf(candidate)
        private val artistKeys = splitImportArtists(candidate.artist).map(::compactKey).filter { it.length >= 2 }

        fun hasTitle(names: List<String>): Boolean = names.any { compactKey(importTitleCore(it)) == titleKey }

        fun isSameSong(song: SongItem, names: List<String>, keys: List<String>): Boolean =
            hasTitle(names) && hasArtist(song) || isVideoOf(names, keys)

        private fun hasArtist(song: SongItem): Boolean =
            listOfNotNull(song.artist, song.customArtist, song.originalArtist).any {
                it.isNotBlank() && importArtistSimilarity(candidate.artist, it) >= ARTIST_MATCH
            }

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
    }
}

/** 歌词里确实有这句话的歌名和那句原文，同名的以排在前面的为准 */
private fun provenLinesIn(found: List<Pair<LyricSongCandidate, LyricExcerpt?>>): List<Pair<String, LyricExcerpt>> = found
    .mapNotNull { (song, line) -> line?.let { titleKeyOf(song) to it } }
    .filter { (title, _) -> title.isNotEmpty() }
    .reversed()

private fun titleKeyOf(song: LyricSongCandidate): String = compactKey(importTitleCore(song.title))

/** [importTitleCore] 把 & 写成 and，没有经过它的名字也要一样，否则 Rock & Roll 对不上自己 */
private fun compactKey(text: String): String = lyricSearchKey(text.replace("&", " and ").replace("＆", " and ")).replace(" ", "")
