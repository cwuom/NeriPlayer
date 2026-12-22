package moe.ouom.neriplayer.mod.broker

import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack

/** 应用为模组提供的能力，由宿主实现；方法被调用时权限已经核对过 */
class ModHostServices(val player: ModPlayer, val library: ModLibrary, val screen: ModScreen) {
    /** 队列和歌单里的全部歌曲。要读完所有歌单，只在认不出模组交回来的歌时才用 */
    internal suspend fun everySong(): List<SongItem> =
        player.queue().songs + library.playlists().flatMap { library.songs(it.id).orEmpty() }
}

/** [id] 是交给模组的名字 */
enum class ModRepeat(val id: String) {
    Off("off"), All("all"), One("one");

    companion object {
        fun find(id: String): ModRepeat? = entries.firstOrNull { it.id == id }
    }
}

class ModPlayerState(
    val song: SongItem?,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long = song?.durationMs ?: 0L,
    val repeat: ModRepeat = ModRepeat.Off,
    val shuffle: Boolean = false,
    val speed: Float = 1f
)

/** [index] 是正在播放的那一首，空队列时是 -1 */
class ModQueue(val songs: List<SongItem>, val index: Int)

/** 都是 LRC 文本，没有的是 null */
class ModLyrics(val lyric: String?, val translated: String?, val romanized: String?)

interface ModPlayer {
    suspend fun state(): ModPlayerState
    suspend fun queue(): ModQueue
    suspend fun lyrics(): ModLyrics?
    suspend fun play()
    suspend fun pause()
    suspend fun toggle()
    suspend fun next()
    suspend fun previous()
    suspend fun seekTo(positionMs: Long)
    suspend fun setRepeat(mode: ModRepeat)
    suspend fun setShuffle(enabled: Boolean)
    suspend fun setSpeed(speed: Float)

    /** 换掉整个队列，从 [index] 开始播放 */
    suspend fun playSongs(songs: List<SongItem>, index: Int)

    /** 加进当前队列，[next] 为真时排在正在播放的后面。返回真正放进去的数量，一起听的房间可能不让改队列 */
    suspend fun enqueue(songs: List<SongItem>, next: Boolean): Int
    suspend fun skipTo(index: Int)
}

class ModLibraryPlaylist(val id: Long, val title: String, val songCount: Int, val favorites: Boolean)

/** 用户自己的本地歌单 */
interface ModLibrary {
    /** 只凭平台编号还原一首歌，不联网 */
    fun rebuild(track: ListenTogetherTrack): SongItem
    suspend fun playlists(): List<ModLibraryPlaylist>

    /** 没有这个歌单时是 null */
    suspend fun songs(playlistId: Long): List<SongItem>?
    suspend fun isFavorite(song: SongItem): Boolean
    suspend fun setFavorite(song: SongItem, favorite: Boolean)
    suspend fun create(title: String, songs: List<SongItem>): Long

    /** 返回真正加进去的数量，已经有的不重复加 */
    suspend fun add(playlistId: Long, songs: List<SongItem>): Int
    suspend fun remove(playlistId: Long, songs: List<SongItem>)
}

/** 要出现在用户眼前的内容。[modName] 一律显示出来，用户才知道不是应用在说话 */
interface ModScreen {
    fun toast(modName: String, message: String)

    /** 等到用户回答为止，关掉时是 null */
    suspend fun ask(modName: String, dialog: ModDialog): JsonElement?
    suspend fun copy(modName: String, text: String)

    /** 把完整地址给用户看过再打开，返回用户有没有同意 */
    suspend fun open(modName: String, url: String): Boolean
    suspend fun share(text: String)
}
