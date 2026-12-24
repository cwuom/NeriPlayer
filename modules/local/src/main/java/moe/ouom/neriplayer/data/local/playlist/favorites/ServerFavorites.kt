package moe.ouom.neriplayer.data.local.playlist.favorites

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.ServerSongStar
import moe.ouom.neriplayer.platform.subsonic.repository.ServerStarResult
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

/** 音乐服务器一侧的喜欢列表 */
interface ServerFavorites {
    /** 已启用的服务器；账号增减、启停后重新发出。同一个账号加了两遍时只算一次，不然每首歌都有两份 */
    val profileIds: Flow<List<String>>

    /** [reread] 为假时，刚写完已经重读过的列表可以直接用 */
    suspend fun starred(profileId: String, reread: Boolean = true): List<SongItem>

    /**
     * 个别歌曲写不进去时在结果里说明；断网、账号失效这类和歌曲无关的问题直接抛出
     *
     * 每次请求前用 [stillWanted] 留下还要写的歌，服务器一收下就调用 [accepted]，后面断网也不会忘记前面写成的
     */
    suspend fun setStarred(profileId: String, songIds: Collection<String>, starred: Boolean,
        stillWanted: (List<String>) -> List<String>, accepted: (Set<String>) -> Unit): ServerStarResult

    /** 不看列表，单独问一首歌现在有没有星标 */
    suspend fun starOf(profileId: String, songId: String): ServerSongStar
}

class SubsonicServerFavorites(private val repository: () -> SubsonicRepository) : ServerFavorites {
    override val profileIds: Flow<List<String>> = flow {
        val accounts = repository().accounts
        accounts.load()
        emitAll(accounts.profiles.map { profiles -> profiles.filter { it.enabled }.distinctBy { it.baseUrl to it.username }.map { it.id } })
    }.distinctUntilChanged()

    override suspend fun starred(profileId: String, reread: Boolean): List<SongItem> =
        repository().catalog(profileId, ServerLibraryCategory.FAVORITES, force = reread).songs

    override suspend fun setStarred(profileId: String, songIds: Collection<String>, starred: Boolean,
        stillWanted: (List<String>) -> List<String>, accepted: (Set<String>) -> Unit): ServerStarResult =
        repository().editor.setStarred(profileId, songIds, starred, stillWanted, accepted)

    override suspend fun starOf(profileId: String, songId: String): ServerSongStar =
        repository().editor.starOf(ServerSongRef(profileId, songId))
}

/** 每台服务器上的歌曲 ID */
internal typealias ServerFavoriteIds = Map<String, Set<String>>

/** 重新导入的下载文件只在来源标记里留着服务器身份，歌单去重也把它当成同一首 */
fun SongItem.serverRef(): ServerSongRef? = ServerSongRef.fromMediaUri(identity().mediaUri)

internal fun serverSongIds(songs: List<SongItem>): ServerFavoriteIds = songs.mapNotNull(SongItem::serverRef)
    .groupBy({ it.profileId }, { it.songId }).mapValues { it.value.toSet() }

internal fun serverFavoriteIds(playlists: List<LocalPlaylist>): ServerFavoriteIds =
    serverSongIds(FavoritesPlaylist.firstOrNull(playlists)?.songs.orEmpty())
