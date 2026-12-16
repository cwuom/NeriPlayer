package moe.ouom.neriplayer.platform.playlistimport

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSearchSongs
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetails
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnrichSources
import moe.ouom.neriplayer.platform.playlistimport.match.PlaylistImportSearchSources
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi

private const val NETEASE_SEARCH_LIMIT = 20

/** B 站搜索的时长档位：只要十分钟以内的，过滤掉合集和长视频 */
private const val BILI_DURATION_UNDER_TEN_MINUTES = 1
private const val BILI_DURATION_ANY = 0

/** 导入歌单的搜索与补齐都走应用里现成的几个客户端 */
class PlaylistImportClientSources(
    private val neteaseClient: NeteaseClient,
    private val biliClient: BiliClient,
    private val qqMusicApi: QQMusicSearchApi,
    private val lyricsMatcher: EditableLyricsMatcher
) : PlaylistImportSearchSources, PlaylistImportEnrichSources {
    override suspend fun searchNetease(keyword: String): List<SongItem> {
        return parseNeteaseSearchSongs(neteaseClient.searchSongsCancellable(keyword, limit = NETEASE_SEARCH_LIMIT))
    }

    override suspend fun searchBili(keyword: String): List<SearchVideoItem> {
        return biliClient.searchVideos(keyword, duration = BILI_DURATION_UNDER_TEN_MINUTES).items.ifEmpty {
            biliClient.searchVideos(keyword, duration = BILI_DURATION_ANY).items
        }
    }

    override suspend fun loadNeteaseSongs(ids: List<Long>): List<SongItem> {
        if (ids.isEmpty()) return emptyList()
        return parseNeteaseSongDetails(neteaseClient.getSongDetailByIdsCancellable(ids))
    }

    override suspend fun loadBiliVideo(bvid: String): SongItem? {
        val video = biliClient.getVideoBasicInfoByBvid(bvid)
        if (video.aid <= 0L) return null
        return SongItem(
            id = video.aid,
            name = video.title,
            artist = video.ownerName,
            album = buildBiliSongAlbum(bvid = video.bvid.ifBlank { bvid }),
            albumId = 0L,
            durationMs = video.durationSec * 1_000L,
            coverUrl = video.coverUrl,
            channelId = "bilibili",
            audioId = video.aid.toString()
        )
    }

    override suspend fun loadQQSong(mid: String): PlaylistImportEntry? {
        val metadata = qqMusicApi.getSongMetadata(mid)
        val details = metadata.details
        if (details.songName.isBlank()) return null
        return PlaylistImportEntry(
            title = details.songName,
            artist = details.singer,
            album = details.album,
            durationMs = metadata.durationMs,
            qqSongMid = mid,
            coverUrl = details.coverUrl,
            raw = details.songName
        )
    }

    override suspend fun searchQQ(keyword: String): List<SongSearchInfo> = qqMusicApi.search(keyword, page = 1)

    override suspend fun matchLyrics(
        request: EditableLyricMatchRequest,
        source: EditableLyricMatchSource
    ): List<RankedEditableLyricMatch> = lyricsMatcher.matchHighConfidenceLyricsForSource(request, source)
}
