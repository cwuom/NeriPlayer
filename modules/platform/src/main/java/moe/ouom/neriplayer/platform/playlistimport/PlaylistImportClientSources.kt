package moe.ouom.neriplayer.platform.playlistimport

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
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

/**
 * 分享的是多 P 视频里的某一 P 时，歌曲要落在那一 P 上：记下它的 cid，名字和时长也用那一 P 的。
 * 不这样做的话播放时只能按标题去猜，猜不中就放成第一 P。
 */
internal fun VideoBasicInfo.toImportSong(requestedBvid: String, page: Int?): SongItem {
    val resolvedBvid = bvid.ifBlank { requestedBvid }
    val whole = SongItem(
        id = aid,
        name = title,
        artist = ownerName,
        album = buildBiliSongAlbum(bvid = resolvedBvid),
        albumId = 0L,
        durationMs = durationSec * 1_000L,
        coverUrl = coverUrl,
        channelId = "bilibili",
        audioId = aid.toString()
    )
    val selected = page?.let { number -> pages.firstOrNull { it.page == number } } ?: return whole
    return whole.copy(
        name = selected.part.ifBlank { title },
        album = buildBiliSongAlbum(cid = selected.cid, bvid = resolvedBvid),
        durationMs = selected.durationSec * 1_000L,
        subAudioId = selected.cid.toString()
    )
}

/** 先只找十分钟以内的，一个也没有才放宽 */
internal suspend fun BiliClient.searchImportVideos(keyword: String): List<SearchVideoItem> =
    searchVideos(keyword, duration = BILI_DURATION_UNDER_TEN_MINUTES).items.ifEmpty {
        searchVideos(keyword, duration = BILI_DURATION_ANY).items
    }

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

    override suspend fun searchBili(keyword: String): List<SearchVideoItem> = biliClient.searchImportVideos(keyword)

    override suspend fun loadNeteaseSongs(ids: List<Long>): List<SongItem> {
        if (ids.isEmpty()) return emptyList()
        return parseNeteaseSongDetails(neteaseClient.getSongDetailByIdsCancellable(ids))
    }

    override suspend fun loadBiliVideo(bvid: String, page: Int?): SongItem? {
        val video = biliClient.getVideoBasicInfoByBvid(bvid)
        if (video.aid <= 0L) return null
        return video.toImportSong(bvid, page)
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
