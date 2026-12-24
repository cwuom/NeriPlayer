package moe.ouom.neriplayer.engine.links

import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreLinkTarget
import moe.ouom.neriplayer.ui.viewmodel.tab.recognizeExploreLink

enum class LinkKind { NETEASE_SONG, NETEASE_PLAYLIST, NETEASE_ARTIST, BILI_VIDEO, BILI_FOLDER, BILI_SEASON, YOUTUBE_VIDEO, YOUTUBE_PLAYLIST, SHORT }

/** [owner] 是收藏夹或合集的主人；短链的 [id] 是网址本身 */
class LinkTarget(val kind: LinkKind, val id: String, val owner: String = "")

/** 安卓探索页认链接的规则 */
object LinkReader {
    fun read(text: String): LinkTarget? = when (val target = recognizeExploreLink(text)) {
        is ExploreLinkTarget.NeteaseSong -> LinkTarget(LinkKind.NETEASE_SONG, target.id.toString())
        is ExploreLinkTarget.NeteasePlaylist -> LinkTarget(LinkKind.NETEASE_PLAYLIST, target.id.toString())
        is ExploreLinkTarget.NeteaseArtist -> LinkTarget(LinkKind.NETEASE_ARTIST, target.id.toString())
        is ExploreLinkTarget.NeteaseShortLink -> LinkTarget(LinkKind.SHORT, target.url)
        is ExploreLinkTarget.BiliShortLink -> LinkTarget(LinkKind.SHORT, target.url)
        is ExploreLinkTarget.BiliVideo -> (target.bvid ?: target.avid?.toString())?.let { LinkTarget(LinkKind.BILI_VIDEO, it) }
        is ExploreLinkTarget.BiliFavoriteFolder -> LinkTarget(LinkKind.BILI_FOLDER, target.mediaId.toString())
        is ExploreLinkTarget.BiliFavoriteFolderByOwner -> LinkTarget(LinkKind.BILI_FOLDER, target.folderId.toString(), target.ownerMid.toString())
        is ExploreLinkTarget.BiliCollection -> LinkTarget(LinkKind.BILI_SEASON, target.seasonId.toString(), target.ownerMid.toString())
        is ExploreLinkTarget.YouTubeVideo -> LinkTarget(LinkKind.YOUTUBE_VIDEO, target.videoId)
        is ExploreLinkTarget.YouTubePlaylist -> LinkTarget(LinkKind.YOUTUBE_PLAYLIST, target.playlistId)
        is ExploreLinkTarget.Unsupported, null -> null
    }
}
