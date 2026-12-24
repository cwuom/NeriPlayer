package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.SavedCollection
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.data.ModCollection
import moe.ouom.neriplayer.mod.broker.data.ModCollectionKind
import moe.ouom.neriplayer.mod.broker.data.ModSavedCollections

/** 媒体库里收藏的歌单、专辑和歌手。[owner] 查出一张 B 站歌单是谁发布的，重新打开它时要用 */
internal class HostCollections(
    private val store: CollectionStore, private val songs: SongBridge, private val owner: suspend (id: String) -> String?
) : ModSavedCollections {
    override suspend fun all(): List<ModCollection> = forMods { store.kept().mapNotNull { it.asCollection() } }

    override suspend fun songs(item: ModCollection): List<SongItem> = forMods {
        val saved = find(item) ?: throw IOException("${item.id} is not saved in the app")
        val kept = store.songs(saved.ref)
        // 在这台设备上点收藏时只记下歌单本身，里面的歌要到平台上读，那是另一项权限
        if (kept.isEmpty() && item.kind != ModCollectionKind.Artist && saved.ref.trackCount > 0) {
            throw IOException("the songs of ${item.id} were not kept when it was saved, read them with neri.platform.songsOf")
        }
        songs.items(kept)
    }

    override suspend fun save(item: ModCollection, songs: List<SongItem>) = forMods {
        val ref = find(item)?.ref ?: reference(item)
        store.setSaved(
            ref.copy(title = item.title, subtitle = item.creator, coverUrl = item.coverUrl, trackCount = item.songCount ?: songs.size), saved = true,
            songs = this.songs.songs(songs)
        )
        if (find(item) == null) throw IOException("it could not be saved")
    }

    override suspend fun remove(item: ModCollection) = forMods {
        val saved = find(item) ?: return@forMods
        store.setSaved(saved.ref, saved = false)
        if (find(item) != null) throw IOException("it could not be removed")
    }

    private suspend fun find(item: ModCollection): SavedCollection? {
        val wanted = item.copy(id = item.plainId())
        return store.kept().firstOrNull { it.asCollection()?.sameAs(wanted) == true }
    }

    /** 歌单页面的编号比歌单多一个开头，两种写法说的是同一张 */
    private fun ModCollection.plainId() =
        if (platform == ModSongs.SOURCE_YOUTUBE && kind == ModCollectionKind.Playlist) id.removePrefix(YouTubeCatalog.PLAYLIST_PREFIX) else id

    private suspend fun reference(item: ModCollection): CollectionRef {
        val id = item.plainId()
        if (item.platform == ModSongs.SOURCE_YOUTUBE) return when (item.kind) {
            ModCollectionKind.Playlist -> CollectionRef(Platform.YOUTUBE, CollectionKind.PLAYLIST, YouTubeCatalog.PLAYLIST_PREFIX + id, "", ownerId = id)
            ModCollectionKind.Artist -> CollectionRef(Platform.YOUTUBE, CollectionKind.ARTIST, id, "")
            ModCollectionKind.Album -> throw unknown(item)
        }
        val number = id.substringAfterLast(':')
        val ref = when (item.platform to item.kind) {
            ModSongs.SOURCE_NETEASE to ModCollectionKind.Playlist -> CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, number, "")
            ModSongs.SOURCE_NETEASE to ModCollectionKind.Album -> CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, number, "")
            ModSongs.SOURCE_NETEASE to ModCollectionKind.Artist -> CollectionRef(Platform.NETEASE, CollectionKind.ARTIST, number, "")
            ModSongs.SOURCE_BILIBILI to ModCollectionKind.Artist -> CollectionRef(Platform.BILIBILI, CollectionKind.ARTIST, number, "")
            ModSongs.SOURCE_BILIBILI to ModCollectionKind.Playlist -> CollectionRef(
                Platform.BILIBILI, if (id.startsWith(SEASON)) CollectionKind.SEASON else CollectionKind.FAVORITE_FOLDER, number, "", ownerId = owner(id).orEmpty()
            )
            else -> throw unknown(item)
        }
        if ((number.toLongOrNull() ?: 0L) <= 0L) throw IOException("$id is not the id of any ${item.kind.id}")
        return ref
    }

    private fun unknown(item: ModCollection) = IOException("the app cannot save ${item.kind.id}s from ${item.platform}")

    /** 模组认得的编号，和平台那边列出来的一致 */
    private fun SavedCollection.asCollection(): ModCollection? {
        val platform = ref.platform.sourceForMods ?: return null
        val kind = when {
            ref.kind == CollectionKind.ARTIST -> ModCollectionKind.Artist
            ref.kind == CollectionKind.ALBUM && ref.platform == Platform.NETEASE -> ModCollectionKind.Album
            else -> ModCollectionKind.Playlist
        }
        return ModCollection(platform, kind, ref.idForMods, ref.title, ref.subtitle, ref.trackCount, ref.coverUrl, savedAt)
    }
}

private const val SEASON = "season:"
private const val SERIES = "series:"

/** 能登录的几个平台在模组那边叫什么 */
internal val Platform.sourceForMods: String?
    get() = when (this) {
        Platform.NETEASE -> ModSongs.SOURCE_NETEASE
        Platform.BILIBILI -> ModSongs.SOURCE_BILIBILI
        Platform.YOUTUBE -> ModSongs.SOURCE_YOUTUBE
        else -> null
    }

internal val CollectionRef.idForMods: String
    get() = when {
        platform == Platform.YOUTUBE && kind != CollectionKind.ARTIST -> ownerId.ifBlank { id.removePrefix(YouTubeCatalog.PLAYLIST_PREFIX) }
        kind == CollectionKind.SEASON -> SEASON + id
        kind == CollectionKind.SERIES -> SERIES + id
        else -> id
    }
