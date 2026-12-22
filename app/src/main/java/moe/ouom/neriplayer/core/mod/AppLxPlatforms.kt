package moe.ouom.neriplayer.core.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLyrics
import moe.ouom.neriplayer.data.model.lyrics.kugou.KugouSongSearchResult
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.LxPlatforms
import moe.ouom.neriplayer.mod.audio.LxSongId
import moe.ouom.neriplayer.mod.audio.LxSongRef
import moe.ouom.neriplayer.platform.lyrics.repository.KugouLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.search.SearchManager
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSearchSongs
import moe.ouom.neriplayer.platform.search.api.SearchApi
import org.json.JSONException

/** 洛雪脚本只会按编号给地址，歌和歌词由应用已有的搜索来找 */
internal class AppLxPlatforms(
    private val searchManager: () -> SearchManager,
    private val qqMusic: () -> SearchApi,
    private val kugou: () -> KugouLyricsRepository,
    private val searchNetease: suspend (query: String, offset: Int, limit: Int) -> String
) : LxPlatforms {
    /** 歌名、歌手和时长都要对上，宁可放不了也不放错歌 */
    override suspend fun find(platform: LxPlatform, song: SongItem): LxSongId? = when (platform) {
        LxPlatform.QQMusic -> findBest(song, MusicPlatform.QQ_MUSIC)?.let(::qqMusicId)
        LxPlatform.Kugou -> findKugou(song)
        LxPlatform.NetEase -> findBest(song, MusicPlatform.CLOUD_MUSIC)?.let { LxSongId(it.id) }
    }

    private suspend fun findBest(song: SongItem, platform: MusicPlatform): SongSearchInfo? =
        searchManager().findBestSearchCandidate(song.name, song.artist, song.durationMs, listOf(platform))

    private suspend fun findKugou(song: SongItem): LxSongId? {
        val results = kugou().searchSongs("${song.name} ${song.artist}")
        val best = searchManager().selectBestSearchCandidate(
            song.name, song.artist, song.durationMs, results.map(::describe)
        ) ?: return null
        return kugouId(results.first { it.hash == best.id })
    }

    private fun describe(result: KugouSongSearchResult) = SongSearchInfo(
        id = result.hash,
        songName = result.title,
        singer = result.artist,
        duration = "%d:%02d".format(result.durationMs / 60_000, result.durationMs / 1000 % 60),
        source = MusicPlatform.QQ_MUSIC,
        albumName = result.album,
        coverUrl = null
    )

    override suspend fun search(platform: LxPlatform, query: String, page: Int): List<SongItem> = when (platform) {
        LxPlatform.QQMusic -> qqMusic().search(query, page).map(::qqMusicSong)
        LxPlatform.Kugou -> kugou().searchPage(query, page).map(::kugouSong)
        LxPlatform.NetEase -> netease(searchNetease(query, (page - 1) * NETEASE_PAGE_SIZE, NETEASE_PAGE_SIZE))
    }

    private fun netease(raw: String): List<SongItem> = try {
        parseNeteaseSearchSongs(raw)
    } catch (error: JSONException) {
        throw IOException("NetEase search returned an unreadable answer", error)
    }

    private fun qqMusicSong(result: SongSearchInfo): SongItem = LxSongRef(LxPlatform.QQMusic, qqMusicId(result)).song(
        title = result.songName,
        artist = result.singer.replace("/", " / "),
        album = result.albumName.orEmpty(),
        durationMs = lxDurationMillis(result.duration),
        coverUrl = result.coverUrl
    )

    private fun kugouSong(result: KugouSongSearchResult): SongItem = LxSongRef(LxPlatform.Kugou, kugouId(result)).song(
        title = result.title,
        artist = result.artist.replace("、", " / "),
        album = result.album.orEmpty(),
        durationMs = result.durationMs,
        coverUrl = result.coverUrl
    )

    private fun qqMusicId(result: SongSearchInfo): LxSongId {
        val keys = result.qqMusicKeys
        return LxSongId(
            songmid = result.id,
            albumId = keys?.albumMid.orEmpty(),
            songId = keys?.songId?.toString(),
            mediaMid = keys?.mediaMid,
            albumMid = keys?.albumMid
        )
    }

    private fun kugouId(result: KugouSongSearchResult) = LxSongId(
        songmid = result.audioId ?: result.id,
        albumId = result.albumId.orEmpty(),
        hash = result.hash,
        hashes = listOfNotNull(
            result.highQualityHash?.let { "320k" to it }, result.losslessHash?.let { "flac" to it }
        ).toMap(),
        albumAudioId = result.id
    )

    override suspend fun lyrics(platform: LxPlatform, id: LxSongId, song: SongItem): ModLyrics? = when (platform) {
        LxPlatform.QQMusic -> qqMusic().getSongInfo(id.songmid).let { lyrics(it.lyric, it.translatedLyric) }
        LxPlatform.Kugou -> kugou().getBestLyricPayload(kugouResult(id, song))?.let { lyrics(it.lyrics, it.translatedLyrics) }
        // 网易云的歌本来就有自己的歌词
        LxPlatform.NetEase -> null
    }

    private fun kugouResult(id: LxSongId, song: SongItem) =
        KugouSongSearchResult(id.songmid, id.hash.orEmpty(), song.name, song.artist, song.album, song.durationMs)

    private fun lyrics(text: String?, translated: String?): ModLyrics? =
        text?.takeIf(String::isNotBlank)?.let { ModLyrics(it, translated?.takeIf(String::isNotBlank)) }

    private companion object {
        const val NETEASE_PAGE_SIZE = 30
    }
}

/** 搜索结果里的时长写作“分:秒”或“时:分:秒” */
internal fun lxDurationMillis(text: String): Long =
    text.split(':').fold(0L) { total, part -> total * 60 + (part.trim().toLongOrNull() ?: 0L) } * 1000
