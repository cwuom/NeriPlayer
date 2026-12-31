package moe.ouom.neriplayer.kmp.mod

import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLyrics
import moe.ouom.neriplayer.data.model.lyrics.kugou.KugouSongSearchResult
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.kmp.lyrics.NeteaseLyricSearch
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.LxPlatforms
import moe.ouom.neriplayer.mod.audio.LxSongId
import moe.ouom.neriplayer.mod.audio.LxSongRef
import moe.ouom.neriplayer.platform.lyrics.api.client.KugouLyricsClient
import moe.ouom.neriplayer.platform.lyrics.repository.KugouLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.search.SearchManager
import moe.ouom.neriplayer.platform.search.api.SearchApi
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi
import okhttp3.OkHttpClient

/** 洛雪脚本只会按编号给地址，歌和歌词由应用已有的搜索来找，和安卓的 AppLxPlatforms 一样 */
internal class HostLxPlatforms(
    private val songs: SongBridge, private val netease: NeteaseApi,
    http: OkHttpClient = TrafficCount.client(TrafficSource.MODS).callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).build(),
    private val qqMusic: SearchApi = QQMusicSearchApi(http),
    private val kugou: KugouLyricsRepository = KugouLyricsRepository(KugouLyricsClient(http))
) : LxPlatforms {
    private val neteaseSearch = NeteaseLyricSearch(netease)
    private val matcher = SearchManager { if (it == MusicPlatform.CLOUD_MUSIC) neteaseSearch else qqMusic }

    /** 歌名、歌手和时长都要对上，宁可放不了也不放错歌 */
    override suspend fun find(platform: LxPlatform, song: SongItem): LxSongId? = forMods {
        when (platform) {
            LxPlatform.QQMusic -> best(song, MusicPlatform.QQ_MUSIC)?.let(::qqMusicId)
            LxPlatform.Kugou -> findKugou(song)
            LxPlatform.NetEase -> best(song, MusicPlatform.CLOUD_MUSIC)?.let { LxSongId(it.id) }
        }
    }

    private suspend fun best(song: SongItem, platform: MusicPlatform): SongSearchInfo? =
        matcher.findBestSearchCandidate(song.name, song.artist, song.durationMs, listOf(platform))

    private suspend fun findKugou(song: SongItem): LxSongId? {
        val results = kugou.searchSongs("${song.name} ${song.artist}")
        val best = matcher.selectBestSearchCandidate(song.name, song.artist, song.durationMs, results.map(::describe)) ?: return null
        return kugouId(results.first { it.hash == best.id })
    }

    private fun describe(result: KugouSongSearchResult) = SongSearchInfo(
        id = result.hash, songName = result.title, singer = result.artist,
        duration = "${result.durationMs / 60_000}:${(result.durationMs / 1000 % 60).toString().padStart(2, '0')}",
        source = MusicPlatform.QQ_MUSIC, albumName = result.album, coverUrl = null
    )

    override suspend fun search(platform: LxPlatform, query: String, page: Int): List<SongItem> = forMods {
        when (platform) {
            LxPlatform.QQMusic -> qqMusic.search(query, page).map(::qqMusicSong)
            LxPlatform.Kugou -> kugou.searchPage(query, page).map(::kugouSong)
            LxPlatform.NetEase -> songs.items(netease.search(query, SearchKind.SONGS, page - 1).songs)
        }
    }

    private fun qqMusicSong(result: SongSearchInfo): SongItem = LxSongRef(LxPlatform.QQMusic, qqMusicId(result)).song(
        title = result.songName, artist = result.singer.replace("/", " / "), album = result.albumName.orEmpty(),
        durationMs = durationMs(result.duration), coverUrl = result.coverUrl
    )

    private fun kugouSong(result: KugouSongSearchResult): SongItem = LxSongRef(LxPlatform.Kugou, kugouId(result)).song(
        title = result.title, artist = result.artist.replace("、", " / "), album = result.album.orEmpty(),
        durationMs = result.durationMs, coverUrl = result.coverUrl
    )

    private fun qqMusicId(result: SongSearchInfo): LxSongId = result.qqMusicKeys.let { keys ->
        LxSongId(result.id, keys?.albumMid.orEmpty(), songId = keys?.songId?.toString(), mediaMid = keys?.mediaMid, albumMid = keys?.albumMid)
    }

    private fun kugouId(result: KugouSongSearchResult) = LxSongId(
        songmid = result.audioId ?: result.id, albumId = result.albumId.orEmpty(), hash = result.hash,
        hashes = listOfNotNull(result.highQualityHash?.let { "320k" to it }, result.losslessHash?.let { "flac" to it }).toMap(),
        albumAudioId = result.id
    )

    override suspend fun lyrics(platform: LxPlatform, id: LxSongId, song: SongItem): ModLyrics? = forMods {
        when (platform) {
            LxPlatform.QQMusic -> qqMusic.getSongInfo(id.songmid).let { lyrics(it.lyric, it.translatedLyric) }
            LxPlatform.Kugou -> kugou.getBestLyricPayload(
                KugouSongSearchResult(id.songmid, id.hash.orEmpty(), song.name, song.artist, song.album, song.durationMs)
            )?.let { lyrics(it.lyrics, it.translatedLyrics) }
            // 网易云的歌本来就有自己的歌词
            LxPlatform.NetEase -> null
        }
    }

    private fun lyrics(text: String?, translated: String?): ModLyrics? =
        text?.takeIf(String::isNotBlank)?.let { ModLyrics(it, translated?.takeIf(String::isNotBlank)) }

    /** 搜索结果里的时长写作“分:秒”或“时:分:秒” */
    private fun durationMs(text: String): Long =
        text.split(':').fold(0L) { total, part -> total * 60 + (part.trim().toLongOrNull() ?: 0L) } * 1000

    private companion object {
        const val CALL_TIMEOUT_S = 12L
    }
}
