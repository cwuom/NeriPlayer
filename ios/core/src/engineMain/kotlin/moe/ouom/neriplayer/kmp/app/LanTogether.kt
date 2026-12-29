package moe.ouom.neriplayer.kmp.app

import android.content.Context
import android.os.SystemClock
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.data.model.lan.LanSessionState
import moe.ouom.neriplayer.engine.lan.LanRooms
import moe.ouom.neriplayer.kmp.lan.LanPlatform
import moe.ouom.neriplayer.kmp.lan.LanPlayer
import moe.ouom.neriplayer.kmp.lan.canSeek
import moe.ouom.neriplayer.kmp.lan.embeddedLyrics
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ROOM_COVERS
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.lanltw.session.LanSessionManager

enum class LanPhase { OFF, CONNECTING, SYNCING, ONLINE, RECONNECTING }

/** 房主允许成员做什么 */
@Serializable
data class LanRules(
    val playPause: Boolean = true,
    /** 编辑队列、切歌和拖动进度是同一个开关 */
    val queue: Boolean = true,
    val volume: Boolean = false
)

data class LanPerson(
    val id: String, val name: String, val isHost: Boolean, val isMe: Boolean, val volume: Float,
    /** 我能不能调这台设备的音量 */
    val canSetVolume: Boolean
)

data class LanNearbyRoom(val id: String, val name: String, val address: String)

data class LanState(
    val phase: LanPhase = LanPhase.OFF,
    val isHost: Boolean = false,
    val roomName: String? = null,
    /** 手动加入时要填的地址和端口，还不知道时为空 */
    val address: String = "",
    val people: List<LanPerson> = emptyList(),
    val rules: LanRules = LanRules(),
    val volume: Float = 1f,
    val canSetVolume: Boolean = false,
    val rttMs: Int = 0,
    val nudgeMs: Int = 0,
    val songTitle: String? = null,
    val songArtist: String = "",
    val isPlaying: Boolean = false,
    /** 点播放按钮会暂停 */
    val pausesOnTap: Boolean = false,
    /** 在等大家都准备好 */
    val isPreparing: Boolean = false,
    val readyCount: Int = 0,
    val waitingFor: List<String> = emptyList(),
    /** 来电或定时让这台设备停了，房间还在继续 */
    val isSuspended: Boolean = false,
    val canPlayPause: Boolean = true,
    val canSeek: Boolean = true,
    /** 出了什么问题，是代码，由界面翻译 */
    val problem: String? = null,
    /** 房主给的歌词每换一份加一 */
    val lyricsVersion: Int = 0
) {
    val isActive: Boolean get() = phase != LanPhase.OFF
    val isSynced: Boolean get() = phase == LanPhase.ONLINE
}

/**
 * 局域网一起听：同一个 Wi-Fi 里的几台设备一起出声，不经过任何服务器。协议和安卓是同一份代码，两边可以混着用。
 *
 * 和云端房间只能二选一。第一次用到时才建立会话
 */
class LanTogether internal constructor(
    private val scope: CoroutineScope,
    private val player: PlayerController,
    private val library: LibraryStore,
    private val resolve: suspend (Song) -> ResolvedStream,
    private val loadLyrics: suspend (Song, embedded: LyricTexts?) -> Lyrics?,
    private val isInCloudRoom: () -> Boolean,
    private val deviceName: String,
    private val coverDirectory: File = File(Context.cacheDir, ROOM_COVERS),
    private val onJoined: () -> Unit
) {
    @Serializable
    private data class Saved(val name: String = "", val nudgeMs: Int = 0, val rules: LanRules = LanRules())

    private val state = MutableStateFlow(LanState())
    private val nearby = MutableStateFlow<List<LanNearbyRoom>>(emptyList())
    private val lyricsVersion = MutableStateFlow(0)
    private var saved = Saved()
    private var isLoaded = false
    private var platform: LanPlatform? = null
    private var room: LanPlayer? = null

    internal val isActive: Boolean get() = state.value.isActive
    /** 在别人的房间里 */
    internal val isFollowing: Boolean get() = state.value.let { it.isActive && !it.isHost }

    val current: LanState get() = state.value

    fun observe(onChange: (LanState) -> Unit): Subscription = Subscription(scope.launch { state.collect { onChange(it) } })
    fun observeNearby(onChange: (List<LanNearbyRoom>) -> Unit): Subscription = Subscription(scope.launch { nearby.collect { onChange(it) } })

    /** 启动时交一次，没有它不能出声 */
    fun attach(platform: LanPlatform) { this.platform = platform }

    // region 会话

    private fun open(): LanSessionManager {
        room?.let { return it.session }
        val rooms = LanRooms()
        val system = checkNotNull(platform) { "attach the platform first" }
        val opened = LanPlayer(
            scope, player, system, rooms, resolve, { song -> loadLyrics(song, if (song.platform == Platform.LOCAL) system.embeddedLyrics(song) else null) },
            coverDirectory, now = SystemClock::elapsedRealtime
        ) { lyricsVersion.value++ }
        val session = rooms.open(
            opened, cloudActive = isInCloudRoom, saveNudge = { value -> change { it.copy(nudgeMs = value) } },
            loadPermissions = { saved.rules.toPermissions() }, savePermissions = { value -> change { it.copy(rules = value.toRules()) } }
        )
        opened.session = session
        session.restoreNudge(saved.nudgeMs)
        room = opened
        scope.launch {
            var wasActive = false
            combine(session.state, lyricsVersion, ::describe).collect { next ->
                state.value = next
                opened.refresh()
                if (next.isActive && !wasActive) onJoined()
                wasActive = next.isActive
            }
        }
        scope.launch { session.discovery.nearby.map { list -> list.map { LanNearbyRoom(it.key, it.name, "${it.address}:${it.port}") } }.collect { nearby.value = it } }
        return session
    }

    private fun describe(now: LanSessionState, lyricsVersion: Int): LanState {
        val room = now.room
        val rules = room?.permissions ?: saved.rules.toPermissions()
        // 还没对上时间就点播放，声音对不齐
        val isReady = now.synced && room != null
        return LanState(
            phase = when (now.phase) {
                "IDLE" -> LanPhase.OFF
                "CONNECTED" -> LanPhase.ONLINE
                "SYNCING" -> LanPhase.SYNCING
                "RECONNECTING" -> LanPhase.RECONNECTING
                else -> LanPhase.CONNECTING
            },
            isHost = now.hosting,
            roomName = room?.name,
            address = if (now.address.isBlank() || now.port <= 0) "" else "${now.address}:${now.port}",
            people = room?.members.orEmpty().map {
                LanPerson(
                    it.id, it.name, it.host, isMe = it.id == now.selfId, volume = it.volume,
                    canSetVolume = it.id == now.selfId || now.synced && (now.hosting || rules.allowsMemberDeviceVolume(now.selfId, it))
                )
            },
            rules = rules.toRules(),
            volume = room?.volume ?: 1f,
            canSetVolume = now.synced && (now.hosting || rules.volume),
            rttMs = now.rttMs.toInt(),
            nudgeMs = now.nudgeMs,
            songTitle = room?.playback?.track?.name,
            songArtist = room?.playback?.track?.artist.orEmpty(),
            isPlaying = room?.playback?.playing == true,
            pausesOnTap = LanSessionManager.playPauseIntent(now) == "PAUSE",
            isPreparing = now.active && (now.pendingPlayback == true || now.preparing || room?.playback?.preparing == true),
            readyCount = room?.members.orEmpty().count { it.outputReady },
            waitingFor = room?.members.orEmpty().filterNot { it.outputReady }.map { it.name },
            isSuspended = now.audioSuspended,
            canPlayPause = !now.active || isReady && (now.hosting || rules.playPause) || now.synced && now.audioSuspended && room?.playback?.playing == true,
            canSeek = now.canSeek,
            problem = now.error,
            lyricsVersion = lyricsVersion
        )
    }

    private fun LanPermissions.toRules() = LanRules(playPause, seek, volume)
    private fun LanRules.toPermissions() = LanPermissions(playPause, queue, volume)

    // endregion

    // region 记住的设置

    /** 读出上次用的名字和偏移，返回名字 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun load(): String = guarded {
        if (!isLoaded) {
            val stored = library.value(KEY)?.let { text -> runCatching { LenientJson.decodeFromString(Saved.serializer(), text) }.getOrNull() } ?: Saved()
            // 读的这一会儿里可能已经改过了，以改的为准
            if (!isLoaded) {
                saved = stored
                isLoaded = true
                room?.session?.restoreNudge(stored.nudgeMs)
            }
        }
        if (!state.value.isActive) state.value = state.value.copy(nudgeMs = saved.nudgeMs, rules = saved.rules)
        saved.name.ifBlank { deviceName.take(MAX_NAME) }
    }

    private fun change(edit: (Saved) -> Saved) {
        saved = edit(saved)
        isLoaded = true
        val text = LenientJson.encodeToString(Saved.serializer(), saved)
        scope.launch { runCatching { library.setValue(KEY, text) } }
    }

    /** 改名字下次进房间才用得上 */
    fun rename(name: String) = remember(name.trim().take(MAX_NAME))

    private fun remember(name: String) { if (name != saved.name) change { it.copy(name = name) } }

    // endregion

    // region 进出房间

    /** 找同一个 Wi-Fi 里的房间。第一次会弹出本地网络权限，所以只在用户打开这一页时找 */
    fun search() = open().let { session -> session.discovery.discover { session.reportError("DISCOVERY") } }

    fun stopSearching() { room?.session?.discovery?.stop() }

    /** 用正在放的歌和队列开一个房间，名字最多 24 个字 */
    fun host(name: String) {
        remember(name.trim())
        open().host(name)
    }

    fun join(room: LanNearbyRoom, name: String) {
        remember(name.trim())
        open().join(room.address, room.id, name)
    }

    /** 附近找不到时，填房主屏幕上显示的地址 */
    fun join(address: String, name: String) {
        remember(name.trim())
        open().join(address.trim(), null, name)
    }

    fun leave() { room?.session?.leave() }

    /** 要进云端房间了，等这边退干净再继续 */
    internal suspend fun leaveForCloud() {
        if (!isActive) return
        room?.session?.leave("CLOUD_ACTIVE")
        state.first { !it.isActive }
    }

    /** 在后台没有声音，系统马上要把应用挂起，房间撑不下去了。好好退出，别让大家等一台不会回应的设备 */
    fun onSuspending() { if (isActive) room?.session?.leave("BACKGROUND") }

    // endregion

    // region 在房间里

    fun togglePlay() = player.togglePlay()

    /** 重新跟上房间。来电之后也靠它接着听 */
    fun sync() { room?.session?.sync() }

    fun setVolume(volume: Float) { room?.session?.setVolume(volume) }
    fun setVolume(volume: Float, personId: String) { room?.session?.setVolume(volume, personId) }

    /** 正数让这台设备早一点出声 */
    fun nudge(deltaMs: Int) = open().nudge(deltaMs)

    fun clearProblem() { room?.session?.clearError() }

    /** 不在房间里时只是记下来，下次开房间用 */
    fun changeRules(rules: LanRules) {
        if (isActive) return room?.session?.setPermissions(rules.toPermissions()) ?: Unit
        change { it.copy(rules = rules) }
        state.value = state.value.copy(rules = rules)
    }

    // endregion

    internal fun lyrics(song: Song): Lyrics? = room?.lyrics(song)

    internal suspend fun thumbnail(url: String): String? = room?.thumbnail(url)

    private companion object {
        const val KEY = "lan_together"
        const val MAX_NAME = 24
    }
}
