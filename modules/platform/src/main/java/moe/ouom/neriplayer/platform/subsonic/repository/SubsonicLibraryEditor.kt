package moe.ouom.neriplayer.platform.subsonic.repository

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind

/** 服务器上刚改过的目录；[playlistId] 只在某个歌单里的歌曲有增减时给出 */
data class ServerLibraryChange(val profileId: String, val category: ServerLibraryCategory, val playlistId: String? = null)

/** 歌单每一行的歌曲 ID，按服务器顺序并保留重复项；[countsHidden] 表示移除时的行号可能把没有给出的歌也算进去 */
internal class ServerPlaylistRows(val songIds: List<String>, val countsHidden: Boolean)

/** 改动服务器上的喜欢、歌单和评分。写入成功后重读对应目录，界面显示的始终是服务器的结果 */
class SubsonicLibraryEditor internal constructor(private val repository: SubsonicRepository) {
    private val mutableChanges = MutableSharedFlow<ServerLibraryChange>(extraBufferCapacity = 16)
    val changes: SharedFlow<ServerLibraryChange> = mutableChanges.asSharedFlow()
    private val playlistChanges = ConcurrentHashMap<Pair<String, String>, Mutex>()

    suspend fun setStarred(profileId: String, songIds: Collection<String>, starred: Boolean) {
        val ids = songIds.distinct()
        if (ids.isEmpty()) return
        try {
            for (part in ids.chunked(SONGS_PER_REQUEST)) star(profileId, part, if (starred) "star" else "unstar")
        } finally {
            published(ServerLibraryChange(profileId, ServerLibraryCategory.FAVORITES))
        }
        NPLogger.i(TAG, "已更新服务器喜欢: profile=$profileId, starred=$starred, songs=${ids.size}")
    }

    /** 有的服务器遇到一首已不在曲库里的歌，就不管它后面的了；这时逐首重写，跳过没有的 */
    private suspend fun star(profileId: String, songIds: List<String>, method: String) {
        try {
            repository.call(profileId, method, lists = mapOf("id" to songIds))
        } catch (error: SubsonicException) {
            if (error.code != SONG_NOT_FOUND) throw error
            if (songIds.size > 1) songIds.forEach { star(profileId, listOf(it), method) }
        }
    }

    /** 歌还在服务器上，而且确实没有星标。文件暂时读不到的歌不出现在喜欢列表里，但星标还在 */
    suspend fun isUnstarred(ref: ServerSongRef): Boolean = try {
        !repository.fetchSong(ref).has("starred")
    } catch (error: SubsonicException) {
        if (error.kind == SubsonicFailureKind.NOT_FOUND) false else throw error
    }

    suspend fun isStarred(album: ServerAlbum): Boolean =
        repository.catalog(album.profileId, ServerLibraryCategory.FAVORITE_ALBUMS).albums.any { it.id == album.id }

    suspend fun isStarred(artist: ServerArtist): Boolean =
        repository.catalog(artist.profileId, ServerLibraryCategory.FAVORITE_ARTISTS).artists.any { it.id == artist.id }

    suspend fun setStarred(album: ServerAlbum, starred: Boolean) {
        try {
            repository.call(album.profileId, if (starred) "star" else "unstar", mapOf("albumId" to album.id))
        } finally {
            published(ServerLibraryChange(album.profileId, ServerLibraryCategory.FAVORITE_ALBUMS))
        }
    }

    suspend fun setStarred(artist: ServerArtist, starred: Boolean) {
        try {
            repository.call(artist.profileId, if (starred) "star" else "unstar", mapOf("artistId" to artist.id))
        } finally {
            published(ServerLibraryChange(artist.profileId, ServerLibraryCategory.FAVORITE_ARTISTS))
        }
    }

    /** 当前账号给这首歌的评分，0 表示没有评过 */
    suspend fun rating(ref: ServerSongRef): Int =
        repository.fetchSong(ref).optInt("userRating").coerceIn(0, MAX_RATING)

    suspend fun setRating(ref: ServerSongRef, rating: Int) {
        require(rating in 0..MAX_RATING) { "Rating out of range" }
        repository.call(ref.profileId, "setRating", mapOf("id" to ref.songId, "rating" to rating.toString()))
    }

    suspend fun createPlaylist(profileId: String, name: String, songs: List<SongItem> = emptyList()) {
        val ids = songs.idsOn(profileId)
        val first = ids.take(SONGS_PER_REQUEST)
        val rest = ids.drop(first.size)
        val title = requiredName(name)
        // 旧版协议新建后不给出歌单。还有歌要接着加时靠新建前的目录认出它，只按名称找会改坏同名的旧歌单
        val known = if (rest.isEmpty()) emptyList() else repository.playlistsNamed(profileId, title)
        val answer = repository.call(profileId, "createPlaylist", mapOf("name" to title), mapOf("songId" to first))
        try {
            if (rest.isNotEmpty()) {
                val created = answer.optJSONObject("playlist")?.let { repository.mapPlaylist(profileId, it) }
                    ?: repository.playlistsNamed(profileId, title).singleOrNull { new -> known.none { it.id == new.id } }
                    ?: throw SubsonicException(-1, "新建的歌单没有出现在目录里", SubsonicFailureKind.INVALID_RESPONSE)
                fill(created, rest)
            }
            NPLogger.i(TAG, "已新建服务器歌单: profile=$profileId, songs=${ids.size}")
        } finally {
            published(ServerLibraryChange(profileId, ServerLibraryCategory.PLAYLISTS))
        }
    }

    /** 只加了一部分的新歌单不留下，用户重试时才不会多出一个同名的 */
    private suspend fun fill(playlist: ServerAlbum, songIds: List<String>) {
        try {
            append(playlist, songIds)
        } catch (error: Exception) {
            withContext(NonCancellable) {
                reread(playlist.listChanged()) { repository.call(playlist.profileId, "deletePlaylist", mapOf("id" to playlist.id)) }
            }
            throw error
        }
    }

    suspend fun renamePlaylist(playlist: ServerAlbum, name: String) =
        updatePlaylist(playlist, mapOf("name" to requiredName(name)))

    suspend fun setPlaylistPublic(playlist: ServerAlbum, public: Boolean) =
        updatePlaylist(playlist, mapOf("public" to public.toString()))

    suspend fun deletePlaylist(playlist: ServerAlbum) {
        repository.call(playlist.profileId, "deletePlaylist", mapOf("id" to playlist.id))
        NPLogger.i(TAG, "已删除服务器歌单: profile=${playlist.profileId}, playlist=${playlist.id}")
        published(playlist.listChanged())
    }

    /** 已在歌单里的歌不重复添加；返回新加的数量 */
    suspend fun addToPlaylist(playlist: ServerAlbum, songs: List<SongItem>): Int = changing(playlist) {
        val existing = repository.playlistRows(playlist).songIds.toSet()
        val added = songs.idsOn(playlist.profileId) - existing
        if (added.isEmpty()) return@changing 0
        try {
            append(playlist, added)
        } finally {
            published(playlist.songsChanged())
        }
        val accepted = countListed(playlist, added)
        NPLogger.i(TAG, "已加入服务器歌单: playlist=${playlist.id}, sent=${added.size}, added=$accepted")
        if (accepted == 0) throw SubsonicException(-1, "歌曲已不在服务器上", SubsonicFailureKind.NOT_FOUND)
        accepted
    }

    /** Navidrome 会跳过已不在曲库里的歌，却照样回答成功；以重读到的歌单为准，读不到时才相信它的回答 */
    private suspend fun countListed(playlist: ServerAlbum, songIds: List<String>): Int {
        var count = songIds.size
        reread(playlist.songsChanged()) {
            val listed = repository.browse(repository.playlistKey(playlist.profileId, playlist.id)).songs.idsOn(playlist.profileId).toSet()
            count = songIds.count(listed::contains)
        }
        return count
    }

    /** 接口只认行号：每次请求前都重读歌单再换算，同一首歌的重复行一起移除；返回移除的行数 */
    suspend fun removeFromPlaylist(playlist: ServerAlbum, songs: List<SongItem>): Int = changing(playlist) {
        val unwanted = songs.idsOn(playlist.profileId).toSet()
        var removed = 0
        var left = Int.MAX_VALUE
        try {
            while (true) {
                val rows = removableRows(playlist)
                val indexes = rows.indices.filter { rows[it] in unwanted }
                // 服务器没有照做时，剩下的不会变少，不能一直重试
                if (indexes.isEmpty() || indexes.size >= left) break
                val part = indexes.takeLast(SONGS_PER_REQUEST)
                left = indexes.size
                removed += part.size
                repository.call(playlist.profileId, "updatePlaylist", mapOf("playlistId" to playlist.id),
                    mapOf("songIndexToRemove" to part.map(Int::toString)))
                if (part.size == indexes.size) break
            }
        } finally {
            if (removed > 0) published(playlist.songsChanged())
        }
        NPLogger.i(TAG, "已移出服务器歌单: playlist=${playlist.id}, rows=$removed")
        removed
    }

    private suspend fun removableRows(playlist: ServerAlbum): List<String> {
        val rows = repository.playlistRows(playlist)
        if (rows.countsHidden && repository.listedSongCount(playlist) != rows.songIds.size) {
            NPLogger.w(TAG, "服务器可能藏起了缺失的歌曲，行号不可靠，不移除: playlist=${playlist.id}")
            throw SubsonicException(-1, "服务器没有给出全部歌曲，按行号会删错歌", SubsonicFailureKind.UNSUPPORTED)
        }
        return rows.songIds
    }

    /** 同一个歌单一次只做一项改动：同时改时行号会对不上，较早的改名也可能最后才返回 */
    private suspend fun <T> changing(playlist: ServerAlbum, change: suspend () -> T): T =
        playlistChanges.computeIfAbsent(playlist.profileId to playlist.id) { Mutex() }.withLock { change() }

    private suspend fun append(playlist: ServerAlbum, songIds: List<String>) {
        for (part in songIds.chunked(SONGS_PER_REQUEST)) {
            repository.call(playlist.profileId, "updatePlaylist", mapOf("playlistId" to playlist.id),
                mapOf("songIdToAdd" to part))
        }
    }

    private suspend fun updatePlaylist(playlist: ServerAlbum, change: Map<String, String>) = changing(playlist) {
        repository.call(playlist.profileId, "updatePlaylist", mapOf("playlistId" to playlist.id) + change)
        published(playlist.listChanged())
    }

    /** 写入已经生效，重读失败只影响显示的新旧，不能当成操作失败 */
    private suspend fun published(change: ServerLibraryChange) {
        try {
            withContext(NonCancellable) {
                reread(change) { repository.browseCache.outdate(repository.catalogKey(change.profileId, change.category)) }
                change.playlistId?.let { id ->
                    reread(change) { repository.browseCache.outdate(repository.playlistKey(change.profileId, id)) }
                }
            }
            // 目录读不到时，歌单里的歌曲仍要更新
            reread(change) { repository.catalog(change.profileId, change.category, force = true) }
            change.playlistId?.let { id ->
                reread(change) { repository.browse(repository.playlistKey(change.profileId, id), force = true) }
            }
        } finally {
            mutableChanges.tryEmit(change)
        }
    }

    private suspend fun reread(change: ServerLibraryChange, read: suspend () -> Unit) {
        try {
            read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "改动后重读服务器目录失败: category=${change.category}", error)
        }
    }

    private fun ServerAlbum.listChanged() = ServerLibraryChange(profileId, ServerLibraryCategory.PLAYLISTS)

    private fun ServerAlbum.songsChanged() = ServerLibraryChange(profileId, ServerLibraryCategory.PLAYLISTS, id)

    private fun List<SongItem>.idsOn(profileId: String): List<String> =
        mapNotNull(ServerSongRef::from).filter { it.profileId == profileId }.map { it.songId }.distinct()

    private fun requiredName(name: String): String = name.trim().also { require(it.isNotEmpty()) { "Playlist name is empty" } }

    companion object {
        private const val TAG = "NERI-SubsonicEdit"
        const val MAX_RATING = 5
        private const val SONG_NOT_FOUND = 70
        // 参数都在地址里，每个 ID 约 30 字节，100 首不会超过常见反向代理的 8 KB 上限
        internal const val SONGS_PER_REQUEST = 100
    }
}
