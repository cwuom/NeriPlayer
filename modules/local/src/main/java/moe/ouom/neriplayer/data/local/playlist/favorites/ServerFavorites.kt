package moe.ouom.neriplayer.data.local.playlist.favorites

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

/** 音乐服务器一侧的喜欢列表 */
interface ServerFavorites {
    /** 已启用的服务器；账号增减、启停后重新发出 */
    val profileIds: Flow<List<String>>

    suspend fun starred(profileId: String): List<SongItem>

    suspend fun setStarred(profileId: String, songIds: Collection<String>, starred: Boolean)

    /** 歌还在服务器上，而且确实没有星标 */
    suspend fun isUnstarred(profileId: String, songId: String): Boolean
}

class SubsonicServerFavorites(private val repository: () -> SubsonicRepository) : ServerFavorites {
    override val profileIds: Flow<List<String>> = flow {
        val accounts = repository().accounts
        accounts.load()
        emitAll(accounts.profiles.map { profiles -> profiles.filter { it.enabled }.map { it.id } })
    }.distinctUntilChanged()

    override suspend fun starred(profileId: String): List<SongItem> =
        repository().catalog(profileId, ServerLibraryCategory.FAVORITES, force = true).songs

    override suspend fun setStarred(profileId: String, songIds: Collection<String>, starred: Boolean) =
        repository().editor.setStarred(profileId, songIds, starred)

    override suspend fun isUnstarred(profileId: String, songId: String): Boolean =
        repository().editor.isUnstarred(ServerSongRef(profileId, songId))
}

/** 记下上次同步后两边都有的歌曲，这样才分得清一首歌是新加的还是被另一边取消的 */
interface ServerFavoriteSharedStore {
    fun read(profileId: String): Set<String>
    fun write(profileId: String, songIds: Set<String>)
    fun clear()
}

class ServerFavoriteSharedPreferences(context: Context) : ServerFavoriteSharedStore {
    private val preferences = context.getSharedPreferences("server_favorite_sync", Context.MODE_PRIVATE)

    override fun read(profileId: String): Set<String> = preferences.getStringSet(profileId, null).orEmpty().toSet()

    override fun write(profileId: String, songIds: Set<String>) = preferences.edit { putStringSet(profileId, songIds) }

    override fun clear() {
        if (preferences.all.isNotEmpty()) preferences.edit { clear() }
    }
}
