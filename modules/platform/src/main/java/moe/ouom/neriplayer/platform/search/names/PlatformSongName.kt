package moe.ouom.neriplayer.platform.search.names

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import moe.ouom.neriplayer.platform.completion.readVideoTitle
import moe.ouom.neriplayer.platform.playlistimport.match.compact
import moe.ouom.neriplayer.platform.playlistimport.match.importArtistSimilarity
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleWithoutNotes
import moe.ouom.neriplayer.platform.playlistimport.match.splitImportArtists

/** 曲库里一首歌用过的歌名和歌手，改过名的歌原来的名字也算 */
internal class LibrarySongName(song: SongItem) {
    val titles: List<String> = listOfNotNull(song.name, song.customName, song.originalName).distinct()
    val titleKeys: List<String> = titles.map(::compactKey)
    val artists: List<String> = listOfNotNull(song.artist, song.customArtist, song.originalArtist).distinct()
}

/** 平台给出的一首歌，用来认曲库里的歌是不是它 */
internal class PlatformSongName(private val title: String, private val artist: String) {
    val titleKey: String = compactKey(importTitleCore(title))

    /** [importTitleCore] 把「演唱会」「现场」写成 live，没有经过它的歌名要用原来的写法比 */
    private val spellings = setOf(titleKey, compactKey(importTitleWithoutNotes(title))).filter { it.isNotEmpty() }
    private val artistKeys = splitImportArtists(artist).map(::compactKey).filter { it.length >= 2 }

    /** 先筛一遍用的便宜比较，对上了也不一定是这首 */
    fun mayBe(song: LibrarySongName): Boolean = song.titleKeys.any { key -> spellings.any { it in key } }

    fun hasTitleOf(song: LibrarySongName): Boolean = song.titles.any { compactKey(importTitleCore(it)) == titleKey }

    fun isSameSong(song: LibrarySongName): Boolean = hasTitleOf(song) && song.artists.any(::isBy) || isVideoOf(song)

    fun isBy(singer: String): Boolean = singer.isNotBlank() && importArtistSimilarity(artist, singer) >= ARTIST_MATCH

    /** 视频标题里同时写着歌名和歌手。歌名要占一段的大半，「晴天娃娃」不是「晴天」，长标题里的 me 也不是那首 ME! */
    private fun isVideoOf(song: LibrarySongName): Boolean {
        if (titleKey.length < 2 || song.titleKeys.none { key -> artistKeys.any { it in key } }) return false
        return song.titles.any { name ->
            val video = readVideoTitle(name, uploader = "")
            video.names(title) && video.mostlyIs(importTitleCore(title).compact()) &&
                splitImportArtists(artist).any(video::mentionsSinger)
        }
    }

    private companion object {
        const val ARTIST_MATCH = 0.75
    }
}

/** [importTitleCore] 把 & 写成 and，没有经过它的名字也要一样，否则 Rock & Roll 对不上自己 */
internal fun compactKey(text: String): String = lyricSearchKey(text.replace("&", " and ").replace("＆", " and ")).replace(" ", "")
