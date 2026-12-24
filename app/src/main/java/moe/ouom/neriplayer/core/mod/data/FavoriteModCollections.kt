package moe.ouom.neriplayer.core.mod.data

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_BILI_ARTIST
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_NETEASE_ARTIST
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_YOUTUBE_ARTIST
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.data.ModCollection
import moe.ouom.neriplayer.mod.broker.data.ModCollectionKind
import moe.ouom.neriplayer.mod.broker.data.ModSavedCollections
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId

/** 媒体库里收藏的歌单、专辑和歌手。[origin] 给出应用重新打开它要用的标识 */
internal class FavoriteModCollections(
    private val open: () -> FavoritePlaylistRepository, private val origin: suspend (platform: String, id: String) -> String?
) : ModSavedCollections {
    private val repository get() = open()

    override suspend fun all(): List<ModCollection> = loaded().mapNotNull { it.asModCollection() }

    override suspend fun songs(item: ModCollection): List<SongItem> =
        find(item)?.songs ?: throw IOException("${item.id} is not saved in the app")

    override suspend fun save(item: ModCollection, songs: List<SongItem>) = write(item.asSaved(), songs)

    private suspend fun write(item: ModCollection, songs: List<SongItem>) {
        val known = find(item)
        val browseId = known?.browseId ?: browseId(item)
        val source = SOURCES[item.platform to item.kind] ?: throw IOException("the app cannot save ${item.kind.id}s from ${item.platform}")
        repository.addFavorite(
            id = known?.id ?: number(item), name = item.title, coverUrl = item.coverUrl, trackCount = item.songCount ?: songs.size,
            source = source, browseId = browseId, playlistId = item.id.takeIf { item.isYouTubePlaylist() },
            subtitle = item.creator, songs = songs
        )
        if (find(item) == null) throw IOException("it could not be saved")
    }

    override suspend fun remove(item: ModCollection) {
        val known = find(item) ?: return
        repository.removeFavorite(known.id, known.source)
        if (find(item) != null) throw IOException("it could not be removed")
    }

    private suspend fun loaded(): List<FavoritePlaylist> {
        if (!repository.awaitInitialized()) throw IOException("the library could not be read")
        return repository.favorites.value
    }

    private suspend fun find(item: ModCollection): FavoritePlaylist? = item.asSaved().let { wanted ->
        loaded().firstOrNull { it.asModCollection()?.sameAs(wanted) == true }
    }

    private suspend fun browseId(item: ModCollection): String? = when {
        item.isYouTubePlaylist() && !item.id.startsWith("MPRE") -> "VL" + item.id.removePrefix("VL")
        item.platform == ModSongs.SOURCE_YOUTUBE -> item.id
        item.kind == ModCollectionKind.Playlist -> origin(item.platform, item.id)
        else -> null
    }

    private fun number(item: ModCollection): Long =
        if (item.platform == ModSongs.SOURCE_YOUTUBE) stableYouTubeMusicId(item.id)
        else item.id.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0L } ?: throw IOException("${item.id} is not the id of any ${item.kind.id}")

    private fun ModCollection.isYouTubePlaylist() = platform == ModSongs.SOURCE_YOUTUBE && kind == ModCollectionKind.Playlist

    /** 应用把 YouTube 的专辑也当歌单收藏 */
    private fun ModCollection.asSaved(): ModCollection =
        if (platform == ModSongs.SOURCE_YOUTUBE && kind == ModCollectionKind.Album) copy(kind = ModCollectionKind.Playlist) else this
}

/** 媒体库里收藏的一项，写成模组认得的样子。不是歌单、专辑和歌手的没有 */
internal fun FavoritePlaylist.asModCollection(): ModCollection? {
    val (platform, kind) = SOURCES.entries.firstOrNull { it.value == source }?.key ?: return null
    return ModCollection(
        platform = platform, kind = kind, id = publicId(platform, kind), title = name, creator = subtitle.orEmpty(),
        songCount = trackCount, coverUrl = coverUrl, savedAt = addedTime
    )
}

/** 模组认得的编号，和平台那边列出来的一致 */
private fun FavoritePlaylist.publicId(platform: String, kind: ModCollectionKind): String = when {
    platform == ModSongs.SOURCE_YOUTUBE && kind == ModCollectionKind.Artist -> browseId ?: "$id"
    platform == ModSongs.SOURCE_YOUTUBE -> playlistId?.takeIf(String::isNotBlank) ?: browseId?.removePrefix("VL") ?: "$id"
    browseId?.startsWith(BILI_COLLECTION) == true -> "season:$id"
    browseId?.startsWith(BILI_SERIES) == true -> "series:$id"
    else -> "$id"
}

private const val BILI_COLLECTION = "bili-playlist/v1/COLLECTION/"
private const val BILI_SERIES = "bili-playlist/v1/SERIES/"
private val SOURCES = mapOf(
    (ModSongs.SOURCE_NETEASE to ModCollectionKind.Playlist) to "netease",
    (ModSongs.SOURCE_NETEASE to ModCollectionKind.Album) to "neteaseAlbum",
    (ModSongs.SOURCE_NETEASE to ModCollectionKind.Artist) to FAVORITE_SOURCE_NETEASE_ARTIST,
    (ModSongs.SOURCE_BILIBILI to ModCollectionKind.Playlist) to "bili",
    (ModSongs.SOURCE_BILIBILI to ModCollectionKind.Artist) to FAVORITE_SOURCE_BILI_ARTIST,
    (ModSongs.SOURCE_YOUTUBE to ModCollectionKind.Playlist) to "youtubeMusic",
    (ModSongs.SOURCE_YOUTUBE to ModCollectionKind.Artist) to FAVORITE_SOURCE_YOUTUBE_ARTIST
)
