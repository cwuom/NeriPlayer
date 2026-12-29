package moe.ouom.neriplayer.kmp.app

import moe.ouom.neriplayer.data.sync.engine.BiliVideoIds
import moe.ouom.neriplayer.engine.imports.ImportCatalog
import moe.ouom.neriplayer.engine.imports.ImportTrack
import moe.ouom.neriplayer.engine.imports.ImportTrackList
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.NeteaseApi

/** 按歌名找歌时要用到的网易云和 B 站接口，导入歌单和听歌识曲共用 */
internal class PlatformCatalog(private val netease: NeteaseApi, private val bili: BiliApi, private val library: LibraryStore) : ImportCatalog {
    override suspend fun searchNetease(keyword: String): List<ImportTrack> =
        netease.search(keyword, SearchKind.SONGS, page = 0).songs.mapNotNull { it.toTrack() }

    override suspend fun neteaseSongs(ids: List<Long>): List<ImportTrack> = netease.songDetails(ids).mapNotNull { it.toTrack() }

    override suspend fun neteasePlaylist(id: Long): ImportTrackList = netease.playlist(ref(Platform.NETEASE, CollectionKind.PLAYLIST, id)).toList()

    override suspend fun neteaseAlbum(id: Long): ImportTrackList = netease.album(ref(Platform.NETEASE, CollectionKind.ALBUM, id)).toList()

    /** 先找十分钟以内的，长视频多半是合集；一条都没有时才放宽 */
    override suspend fun searchBili(keyword: String): List<ImportTrack> =
        bili.searchVideos(keyword, page = 0, duration = 1).first.ifEmpty { bili.searchVideos(keyword, page = 0).first }.mapNotNull { (song, plays) -> song.toTrack(plays) }

    override suspend fun biliVideo(bvid: String, page: Int?): ImportTrack? =
        bili.video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, bvid, title = ""), library).songs.let { it.getOrNull((page ?: 1) - 1) ?: it.firstOrNull() }?.toTrack()

    override suspend fun biliFavorite(id: Long): ImportTrackList = bili.favoriteFolder(ref(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, id)).toList()

    private fun ref(platform: Platform, kind: CollectionKind, id: Long) = CollectionRef(platform, kind, id.toString(), title = "")

    private fun CollectionDetail.toList() = ImportTrackList(ref.title, songs.mapNotNull { it.toTrack() }, ref.trackCount)

    private fun Song.toTrack(plays: Long? = null): ImportTrack? {
        val isVideo = platform == Platform.BILIBILI
        return ImportTrack(
            id = (if (isVideo) BiliVideoIds.toAid(id) else id.toLongOrNull()) ?: return null,
            bvid = id.takeIf { isVideo }, part = partId.takeIf { it > 0 }, title = title, artist = artist, album = album,
            durationMs = durationMs, coverUrl = coverUrl, plays = plays, payload = this
        )
    }
}
