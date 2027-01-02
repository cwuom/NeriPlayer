package moe.ouom.neriplayer.platform.search.names

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.completion.Script
import moe.ouom.neriplayer.platform.completion.key
import moe.ouom.neriplayer.platform.completion.readVideoTitle
import moe.ouom.neriplayer.platform.completion.script
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.splitImportArtists

/** 曲库里的这首歌还叫 [name]；[sameSinger] 为 false 时只有歌名一样，可能是翻唱 */
data class OtherNameMatch(val name: String, val sameSinger: Boolean)

/**
 * 判断曲库里的歌是不是也叫 [words]
 *
 * 平台的搜索也会给出歌手名、歌词或者听众相近的歌，所以光是搜到不算数：
 * 要么平台写明了译名，要么有视频把两个名字和歌手写在了一起
 */
class OtherNameMatcher(candidates: List<OtherNameCandidate>, private val words: String) {
    private val key = compactKey(words)
    private val songs = candidates.filterNot { it.isVideo }.mapNotNull(::songNamed)
    private val videos = candidates.filter { it.isVideo }.map { VideoOfSong(it, words) }.filter { it.isNamed }

    val isEmpty: Boolean get() = songs.isEmpty() && videos.isEmpty()
    private val songsById = songs.mapNotNull { song -> song.candidate.neteaseId?.let { it to song } }.toMap()
    val neteaseIds: Set<Long> = songsById.keys

    /** 这些歌可能叫的原名，用来去缓存的歌单里找 */
    val titles: Set<String> = songs.mapTo(LinkedHashSet()) { it.candidate.title } + videos.flatMap { it.originalTitles }

    /** [neteaseId] 要是这首歌自己的编号；只是歌词从那里来的不行，翻唱也会配原唱的歌词 */
    fun match(song: SongItem, neteaseId: Long? = null): OtherNameMatch? {
        neteaseId?.let(songsById::get)?.let { return OtherNameMatch(it.otherName, sameSinger = true) }
        val name = LibrarySongName(song)
        return matchSong(name) ?: if (videos.any { it.names(name) }) OtherNameMatch(words, sameSinger = true) else null
    }

    private fun matchSong(name: LibrarySongName): OtherNameMatch? {
        val near = songs.filter { it.platform.mayBe(name) }
        near.find { it.platform.isSameSong(name) }?.let { return OtherNameMatch(it.otherName, sameSinger = true) }
        // 多半是翻唱，译名还是一样；也可能碰巧同名，所以不算同一首
        return near.find { it.platform.hasTitleOf(name) }?.let { OtherNameMatch(it.otherName, sameSinger = false) }
    }

    /** 歌名本来就是 [words] 的不用留，按歌名已经搜过了 */
    private fun songNamed(candidate: OtherNameCandidate): NamedSong? {
        val platform = PlatformSongName(candidate.title, candidate.artist)
        if (platform.titleKey.isEmpty() || platform.titleKey == key) return null
        return otherNameOf(candidate)?.let { NamedSong(candidate, platform, it) }
    }

    /** 名字没输完也算，但至少要有一半：别名里还会写「电影《……》主题曲」这种话 */
    private fun otherNameOf(candidate: OtherNameCandidate): String? {
        val names = candidate.otherNames.map { it to compactKey(it) }
        val found = names.find { it.second == key } ?: names.find { (_, name) -> key in name && key.length * 2 >= name.length }
        return found?.first
    }

    private class NamedSong(val candidate: OtherNameCandidate, val platform: PlatformSongName, val otherName: String)
}

/** 标题里写着 [words] 的视频，再看标题里有没有曲库里某首歌的原名和歌手 */
private class VideoOfSong(private val candidate: OtherNameCandidate, private val words: String) {
    private val reading = readVideoTitle(candidate.title, candidate.artist)
    private val titleKey = compactKey(candidate.title)
    private val wordsScript = mainScript(words)
    private val uploader = PlatformSongName(candidate.title, candidate.artist)

    /** 一个视频里有好几首歌时，写在一起的名字不是同一首 */
    val isNamed: Boolean = !severalSongs.containsMatchIn(candidate.title) && reading.names(words)

    /** 标题里用另一种文字写的几段，里面可能有原名 */
    val originalTitles: List<String> get() = reading.titles.filter { it.length >= 2 && mainScript(it) != wordsScript }

    fun names(song: LibrarySongName): Boolean = song.titles.any { title ->
        val key = compactKey(importTitleCore(title))
        // 便宜的比较先做：曲库可能有上万首
        key.length >= 2 && key in titleKey && mainScript(title) != wordsScript && reading.names(title) && hasSinger(song, key) &&
            !isMedley(title, song)
    }

    /** 「幻昼 × River Flows In You」是连着弹两首，不是一首歌的两个名字 */
    private fun isMedley(title: String, song: LibrarySongName): Boolean {
        val singers = song.artists.flatMap(::splitImportArtists).map { it.key() }
        return listOf(words, importTitleCore(title)).any { reading.joinsAnother(it.key(), singers) }
    }

    /** 歌名和歌手同名时，标题里那几个字只能算歌名 */
    private fun hasSinger(song: LibrarySongName, title: String): Boolean = song.artists.flatMap(::splitImportArtists)
        .any { singer -> compactKey(singer) != title && (reading.mentionsSinger(singer) || uploader.isBy(singer)) }

    private companion object {
        val severalSongs = Regex("""《[^》]*》.*《|合集|歌单|串烧|盘点|连唱|混剪""")

        /** 原名和译名用的文字不同；同一种文字的两个名字多半是两首歌 */
        fun mainScript(text: String): Script? = scripts.firstOrNull { script -> text.any { it.script() == script } }

        /** 日文、韩文里也常有汉字，所以汉字排在后面 */
        val scripts = listOf(Script.KANA, Script.HANGUL, Script.HAN, Script.LATIN)
    }
}
