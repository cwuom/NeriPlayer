package moe.ouom.neriplayer.platform.library

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliVideoIdCodec
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliBvidOrNull
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportBiliVideo
import moe.ouom.neriplayer.platform.playlistimport.match.toImportSongItem
import moe.ouom.neriplayer.platform.playlistimport.searchImportVideos
import moe.ouom.neriplayer.platform.playlistimport.source.toImportEntry

private const val PLATFORM = "Bilibili"

/** 收藏夹就是歌单，里面的每个视频是一首歌 */
class BiliAccountLibrary(private val client: BiliClient, private val pauseMs: Long = WRITE_PAUSE_MS) : AccountLibrary {
    override val signedIn: Boolean get() = client.loginAccountMid() != null

    override suspend fun playlists(): List<AccountPlaylist> = ask {
        val account = client.loginAccountMid() ?: throw IOException("not signed in to $PLATFORM")
        val folders = client.getUserCreatedFavFoldersResult(account)
        if (!folders.isComplete) throw IOException("the folders could not be read completely, try again later")
        folders.items.map {
            AccountPlaylist(it.mediaId.toString(), it.title, it.count, coverUrl = it.coverUrl.ifBlank { null })
        }
    }

    override suspend fun songs(playlistId: String): List<SongItem> = ask {
        videosOf(playlistNumber(playlistId)).mapNotNull { it.toImportEntry()?.resolvedSong }
    }

    override suspend fun find(playlistId: String, songs: List<SongItem>): List<SongItem> {
        val wanted = songs.map(::videoId).toHashSet()
        return songs(playlistId).filter { it.id in wanted }
    }

    override suspend fun search(query: String): List<SongItem> = ask {
        client.searchVideos(query).items.map { it.toImportSongItem() }
    }

    override suspend fun match(wanted: ImportTrackCandidate): AccountSongMatch? = ask {
        bestMatch(
            wanted, client::searchImportVideos, { entry, video -> scoreImportBiliVideo(entry, video).score }, { it.toImportSongItem() }
        )
    }

    override suspend fun create(title: String): String = ask { client.favorites.create(title).toString() }

    /** 一次只能加一个，太快会被拦下 */
    override suspend fun add(playlistId: String, songs: List<SongItem>): Int = ask {
        val folder = playlistNumber(playlistId)
        val present = client.getFavFolderResourceIds(folder).videoIds()
        addVideos(songs.map(::videoId).distinct().filterNot(present::contains), pauseMs) { client.favorites.add(folder, it) }
    }

    override suspend fun remove(playlistId: String, songs: List<SongItem>): Int = ask {
        val folder = playlistNumber(playlistId)
        val saved = client.getFavFolderResourceIds(folder).savedAmong(songs.map(::videoId).distinct()) {
            videosOf(folder).map { FavResourceId(it.type, it.id) }.videoIds()
        }
        inSteps(saved, REMOVE_BATCH, pauseMs) { client.favorites.remove(folder, it) }
    }

    private suspend fun videosOf(folder: Long): List<FavResourceItem> {
        val videos = client.getAllFavFolderItemsResult(folder, client.getFavFolderContents(folder))
        if (!videos.isComplete) throw IOException("the folder $folder could not be read completely, try again later")
        return videos.items
    }

    override suspend fun setLiked(song: SongItem, liked: Boolean): Unit =
        throw IOException("$PLATFORM has no list of liked songs, use a favorites folder instead")

    private suspend fun <T> ask(request: suspend () -> T): T = accountRequest(PLATFORM) {
        requireSignedIn(signedIn, PLATFORM)
        request()
    }

    /** 模组给的编号可能是 BV 号；旧版存的数字里混着分 P 序号，歌曲自己记着 BV 号时以它为准 */
    private fun videoId(song: SongItem): Long {
        song.biliBvidOrNull()?.let(BiliVideoIdCodec::bvidToAid)?.takeIf { it > 0L }?.let { return it }
        val id = song.audioId ?: song.id.toString()
        return (id.toLongOrNull() ?: BiliVideoIdCodec.bvidToAid(id)).takeIf { it > 0L }
            ?: throw IOException("${song.name} is not a video from $PLATFORM")
    }

    private companion object {
        const val REMOVE_BATCH = 50
    }
}
