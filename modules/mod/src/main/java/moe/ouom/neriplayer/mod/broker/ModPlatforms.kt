package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem

/** 内置平台。[id] 与歌曲的 `source` 一致，[name] 是界面上显示的名字 */
class ModPlatform(val id: String, val name: String, val signedIn: Boolean)

/** [id] 只属于列出它的那个账号，换了账号就用不了。[liked] 是平台自己的“我喜欢的音乐” */
class ModPlatformPlaylist(
    val id: String, val title: String, val songCount: Int, val liked: Boolean = false, val coverUrl: String? = null
)

/** 用户还没有在应用里登录 [platform] */
class ModSignedOutException(val platform: String) : IOException("not signed in to $platform")

/** 比对两首歌是不是同一首时用得上的内容 */
class ModSongFacts(val title: String, val artist: String, val album: String, val durationMs: Long)

/** [score] 满分 100，[sure] 表示可以直接采用 */
class ModSongMatch(val song: SongItem, val score: Int, val sure: Boolean)

/** 候选里的第 [index] 首最像 */
class ModClosest(val index: Int, val score: Int, val sure: Boolean)

/**
 * 用户在应用里登录的内置平台账号，由宿主实现
 *
 * 模组只能通过这里读写歌单，拿不到登录凭据。做不到的事和没登录都抛 IOException
 */
interface ModPlatforms {
    suspend fun all(): List<ModPlatform>
    suspend fun playlists(platform: String): List<ModPlatformPlaylist>
    suspend fun songs(platform: String, playlistId: String): List<SongItem>

    /** [songs] 里现在就在这个歌单里的那些，歌名等内容以账号里的为准 */
    suspend fun find(platform: String, playlistId: String, songs: List<SongItem>): List<SongItem>
    suspend fun search(platform: String, query: String): List<SongItem>

    /** 在 [platform] 上找同一首歌，没有像样的结果时是 null */
    suspend fun match(platform: String, song: SongItem): ModSongMatch?

    /** 只比较文字和时长，不联网 */
    fun closest(song: ModSongFacts, candidates: List<ModSongFacts>): ModClosest?
    suspend fun create(platform: String, title: String): String

    /** 返回加进去的数量 */
    suspend fun add(platform: String, playlistId: String, songs: List<SongItem>): Int
    suspend fun remove(platform: String, playlistId: String, songs: List<SongItem>): Int
    suspend fun setLiked(platform: String, song: SongItem, liked: Boolean)
}
