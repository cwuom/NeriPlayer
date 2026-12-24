package moe.ouom.neriplayer.ui.screen.mod.place

import moe.ouom.neriplayer.core.mod.data.asModCollection
import moe.ouom.neriplayer.core.mod.source.toModTarget
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemType
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.viewmodel.artist.toCreatorPlaylist
import moe.ouom.neriplayer.ui.viewmodel.artist.toCreatorSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.isYouTubeMusicAlbum
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylistKind
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist

/*
 * 应用里的歌单、专辑和歌手，写成交给模组的样子。编号和 `neri.library`、平台账号里列出来的一致，
 * 只有本地的专辑和歌手、自建服务器上的没有能公开的编号，换成一串只用来认出是同一个的字符
 */

private const val HASH_CHARS = 24

private fun hashed(vararg parts: String): String = ModManifestParser.sha256Hex(parts.joinToString("\n")).take(HASH_CHARS)

internal fun PlaylistSummary.modSubject() =
    ModSubject.Collection(ModSubject.PLAYLIST, ModSongs.SOURCE_NETEASE, "$id", name, picUrl, songCount = trackCount)

internal fun AlbumSummary.modSubject() =
    ModSubject.Collection(ModSubject.ALBUM, ModSongs.SOURCE_NETEASE, "$id", name, picUrl, songCount = size)

internal fun NeteaseArtistSummary.modSubject(coverUrl: String? = null) = neteaseArtistSubject(id, name, coverUrl)

internal fun neteaseArtistSubject(id: Long, name: String, coverUrl: String?) =
    ModSubject.Collection(ModSubject.ARTIST, ModSongs.SOURCE_NETEASE, "$id", name, coverUrl)

/** 网易云的歌单和专辑共用一个详情页，[album] 说是哪一种 */
internal fun neteaseCollectionSubject(id: Long, album: Boolean, title: String, coverUrl: String?, songCount: Int?) =
    ModSubject.Collection(if (album) ModSubject.ALBUM else ModSubject.PLAYLIST, ModSongs.SOURCE_NETEASE, "$id", title, coverUrl, songCount = songCount)

/** 稍后再看的编号就是账号的编号，不能交给模组 */
internal fun BiliPlaylist.modSubject(): ModSubject.Collection? =
    biliSubject(kind.name, mediaId, title, coverUrl, subtitle, count)

private fun biliSubject(kind: String?, id: Long, title: String, coverUrl: String?, creator: String?, songCount: Int) =
    if (kind == BiliPlaylistKind.WATCH_LATER.name) null
    else ModSubject.Collection(ModSubject.PLAYLIST, ModSongs.SOURCE_BILIBILI, biliNumber(kind, id), title, coverUrl, creator, songCount)

private fun biliNumber(kind: String?, id: Long): String = when (kind) {
    BiliPlaylistKind.COLLECTION.name -> "season:$id"
    BiliPlaylistKind.SERIES.name -> "series:$id"
    else -> "$id"
}

internal fun BiliUploaderSummary.modSubject() =
    ModSubject.Collection(ModSubject.ARTIST, ModSongs.SOURCE_BILIBILI, "$mid", name, avatarUrl)

internal fun YouTubeMusicPlaylist.modSubject() = ModSubject.Collection(
    if (isYouTubeMusicAlbum()) ModSubject.ALBUM else ModSubject.PLAYLIST, ModSongs.SOURCE_YOUTUBE,
    playlistId.ifBlank { browseId.removePrefix("VL") }, title, coverUrl, creatorName, trackCount.takeIf { it > 0 }
)

internal fun YouTubeMusicCreatorSummary.modSubject() =
    ModSubject.Collection(ModSubject.ARTIST, ModSongs.SOURCE_YOUTUBE, browseId, title, coverUrl)

/** 歌手页上的一格可能是歌、专辑、歌单或者别的歌手，歌不在这里 */
internal fun YouTubeMusicCreatorItem.modSubject(): ModSubject.Collection? = when (type) {
    YouTubeMusicCreatorItemType.Creator -> toCreatorSummary()?.modSubject()
    YouTubeMusicCreatorItemType.Album, YouTubeMusicCreatorItemType.Playlist -> toCreatorPlaylist()?.modSubject()
    YouTubeMusicCreatorItemType.Song, YouTubeMusicCreatorItemType.Video -> null
}

/** [title] 是界面上显示的名字，系统歌单的跟着语言走 */
internal fun LocalPlaylist.modSubject(title: String = name) =
    ModSubject.Collection(ModSubject.PLAYLIST, ModSongs.SOURCE_LOCAL, "$id", title, customCoverUrl, songCount = songs.size)

internal fun LocalAlbumSummary.modSubject(title: String = this.title) = localAlbumSubject(key, title, artist, tracks.size)

internal fun localAlbumSubject(key: String, title: String, artist: String, songCount: Int) =
    ModSubject.Collection(ModSubject.ALBUM, ModSongs.SOURCE_LOCAL, hashed("album", key), title, creator = artist, songCount = songCount)

internal fun LocalArtistSummary.modSubject() = localArtistSubject(name, songs.size)

internal fun localArtistSubject(name: String, songCount: Int) =
    ModSubject.Collection(ModSubject.ARTIST, ModSongs.SOURCE_LOCAL, hashed("artist", name), name, songCount = songCount)

/** 流派和歌手的热门歌曲也是一组歌，和歌单一样看待；类型写进编号，免得和同 ID 的专辑认成一个 */
internal fun ServerAlbum.modSubject() = ModSubject.Collection(
    if (kind == ServerCollectionKind.ALBUM) ModSubject.ALBUM else ModSubject.PLAYLIST, ModSongs.SOURCE_SERVER,
    hashed(kind.name.lowercase(), profileId, id), name, creator = artist, songCount = songCount
)

internal fun ServerArtist.modSubject() =
    ModSubject.Collection(ModSubject.ARTIST, ModSongs.SOURCE_SERVER, hashed("artist", profileId, id), name)

internal fun ModPlaylist.modSubject() =
    ModSubject.Collection(ModSubject.PLAYLIST, modId, id, title, coverUrl, creator.ifBlank { null }, songCount)

internal fun ModAlbum.modSubject() = ModSubject.Collection(ModSubject.ALBUM, modId, id, title, coverUrl, artist.ifBlank { null }, songCount)

internal fun ModArtist.modSubject() = ModSubject.Collection(ModSubject.ARTIST, modId, id, name, coverUrl)

/** 模组平台上的一项。一首歌不在这里 */
internal fun ModTarget.modSubject(): ModSubject.Collection? =
    if (kind == ModTargetKind.Song) null else ModSubject.Collection(kind.id, modId, id, title, coverUrl, subtitle, songCount)

internal fun FavoritePlaylist.modSubject(): ModSubject.Collection? = toModTarget()?.modSubject() ?: savedSubject()

private fun FavoritePlaylist.savedSubject(): ModSubject.Collection? {
    val saved = asModCollection() ?: return null
    if (source == "youtubeMusic") return youTubeSubject(browseId, playlistId, name, coverUrl, trackCount)
    return ModSubject.Collection(saved.kind.id, saved.platform, saved.id, saved.title, saved.coverUrl, saved.creator, saved.songCount)
}

/** 收藏和播放记录里没有写是歌单还是专辑，和打开它时一样按编号认 */
private fun youTubeSubject(browseId: String?, playlistId: String?, title: String, coverUrl: String?, songCount: Int) =
    YouTubeMusicPlaylist(browseId.orEmpty(), playlistId.orEmpty(), title, "", coverUrl.orEmpty(), songCount).modSubject()

/** 首页“继续播放”里的一项。[title] 是界面上显示的名字，不认识的来源没有菜单 */
internal fun UsageEntry.modSubject(title: String = name): ModSubject.Collection? = when (source.lowercase()) {
    "local" ->
        ModSubject.Collection(ModSubject.PLAYLIST, ModSongs.SOURCE_LOCAL, "$id", title, picUrl, songCount = trackCount)
    "localartist" -> localArtistSubject(name, trackCount)
    "netease" -> neteaseCollectionSubject(id, album = false, title, picUrl, trackCount)
    "neteasealbum" -> neteaseCollectionSubject(id, album = true, title, picUrl, trackCount)
    "bili" -> biliSubject(subtype, id, title, picUrl, creator = null, trackCount)
    "youtubemusic" -> youTubeSubject(browseId, playlistId, title, picUrl, trackCount)
    else -> null
}
