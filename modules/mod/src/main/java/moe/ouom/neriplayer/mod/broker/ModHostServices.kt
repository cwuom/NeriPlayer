package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus
import moe.ouom.neriplayer.mod.broker.data.ModUserData
import moe.ouom.neriplayer.mod.haptic.ModHaptics
import moe.ouom.neriplayer.mod.haptic.ModVibration
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.live.ModLive
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ModHomeSection

/** 应用为模组提供的能力，由宿主实现；方法被调用时权限已经核对过 */
class ModHostServices(
    val player: ModPlayer, val library: ModLibrary, val screen: ModScreen, val platforms: ModPlatforms, val data: ModUserData,
    val device: ModDevice, val live: ModLive = ModLive.None,
    val sound: ModSoundOutput = ModSoundOutput { AudioChainStatus(AudioChainReason.UNAVAILABLE) }, val radio: ModRadioPlayer = ModRadioPlayer.None
) {
    /** 队列和歌单里的全部歌曲。要读完所有歌单，只在认不出模组交回来的歌时才用 */
    internal suspend fun everySong(): List<SongItem> =
        player.queue().songs + library.playlists().flatMap { library.songs(it.id).orEmpty() }
}

/** 播放器里真正处理声音的那一段，模组只能问它现在怎么样 */
fun interface ModSoundOutput {
    fun status(): AudioChainStatus
}

/** [id] 是交给模组的名字 */
enum class ModRadioPhase(val id: String) { Off("off"), Starting("starting"), Playing("playing") }

/** 模组自己音源的无限漫游，放完了应用接着去要。[modId] 总是正在调用的那个模组，管不到别人的 */
interface ModRadioPlayer {
    /** [song] 不为空时从它开始放相近的。音源不会挑歌，或者还没登录时抛出 [IOException] */
    suspend fun start(modId: String, song: SongItem?)

    /** 正在放的不是它的漫游时什么也不做 */
    suspend fun stop(modId: String)
    suspend fun phase(modId: String): ModRadioPhase

    object None : ModRadioPlayer {
        override suspend fun start(modId: String, song: SongItem?) = throw IOException("there is no radio here")
        override suspend fun stop(modId: String) = Unit
        override suspend fun phase(modId: String) = ModRadioPhase.Off
    }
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
    val speed: Float = 1f,
    /** 放的只是一段试听时才有 */
    val limit: PlaybackLimit? = null
)

/** [index] 是正在播放的那一首，空队列时是 -1 */
class ModQueue(val songs: List<SongItem>, val index: Int)

/** 都是 LRC 文本，没有的是 null */
class ModLyrics(val lyric: String?, val translated: String?, val romanized: String?)

interface ModPlayer {
    /** 正在放的和接着要放的歌，没有在放时是空的。只读内存，会从后台线程调用 */
    fun upcoming(): List<SongItem> = emptyList()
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

    /**
     * 本地的收藏和平台账号双向同步时，移出收藏等于在账号里取消喜欢，返回会跟着消失的那些，内容以应用知道的为准。
     * [playlistId] 为空时说的就是收藏，不影响账号时是 null
     */
    suspend fun syncedRemoval(playlistId: Long?, songs: List<SongItem>): ModRemoval?

    /** 往这个歌单里加歌时，平台账号里会不会跟着多出来。[playlistId] 为空时说的就是收藏 */
    suspend fun isSynced(playlistId: Long?): Boolean
}

/** 要出现在用户眼前的内容。[modName] 一律显示出来，用户才知道不是应用在说话 */
interface ModScreen {
    /** 应用是不是正开在用户眼前 */
    val visible: Boolean

    /** 问用户要不要打开一项权限或选项 */
    suspend fun consent(question: ModConsent): ModConsentAnswer
    fun toast(modName: String, message: String)

    /** 屏幕底部的一条提示，等它没了才返回。没有开在用户眼前时不显示 */
    suspend fun snackbar(modName: String, snackbar: ModSnackbar): ModSnackbarEnd = ModSnackbarEnd.Dismissed

    /** 首页现在有哪些部分，按用户排的先后 */
    suspend fun homeSections(): List<ModHomeSection> = emptyList()

    /** 打开应用自己的一页 */
    fun show(page: AppPage) = Unit

    /** 等到用户回答为止，关掉时是 null */
    suspend fun ask(modName: String, dialog: ModDialog): JsonElement?

    /** 一直显示到用户点了取消才返回，协程被取消时收走 */
    suspend fun progress(modName: String, progress: ModProgress)
    suspend fun copy(modName: String, text: String)

    /** 把完整地址给用户看过再打开，返回用户有没有同意 */
    suspend fun open(modName: String, url: String): Boolean
    suspend fun share(text: String)

    /** 打开这个模组的一个页面 */
    fun openPage(modId: String, target: ModPageTarget)

    /** 从内置平台的账号里删东西之前问一次，关掉算不同意 */
    suspend fun confirmRemoval(modName: String, removal: ModRemoval): Boolean
}

/** 手机本身。长短、快慢和幅度在交到这里之前已经限制过 */
interface ModDevice {
    /** 返回有没有震。用户在应用里关掉了震动，或者手机不会震时是 false */
    fun vibrate(vibration: ModVibration): Boolean
    fun haptics(): ModHaptics

    /** 响一下提示音，返回有没有响，手机静音时是 false。放不了或者太长时抛出 IOException */
    fun sound(sound: ByteArray, volume: Float): Boolean

    /** 媒体音量。声音正在别的设备上播放时抛出 IOException */
    fun volume(): ModVolume
    fun setVolume(level: Int)
}

/** 第几格和一共几格 */
class ModVolume(val level: Int, val max: Int)

/** 模组能打开的应用自己的页面。`Cover` 是全屏看封面 */
enum class AppPage(val id: String) {
    Player("player"), Cover("cover"), Lyrics("lyrics"), Queue("queue")
}

/** [playlist] 为空时是取消喜欢。歌名和歌单名各占一行，换行和改变文字方向的符号冒充不了别的话 */
class ModRemoval(val platform: String, playlist: String?, songs: List<SongItem>) {
    val playlist: String? = playlist?.let(::oneLine)
    val songs: List<String> = songs.map { oneLine("${it.name} - ${it.artist}") }

    private fun oneLine(text: String): String = text.replace(UNSEEN, " ").trim().take(MAX_LINE_CHARS)

    private companion object {
        const val MAX_LINE_CHARS = 120
        val UNSEEN = Regex("[\\s\\p{Cc}\\u200e\\u200f\\u2028-\\u202e\\u2066-\\u2069]+")
    }
}
