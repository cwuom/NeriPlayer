package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.app.SongStation
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModRadioPhase
import moe.ouom.neriplayer.mod.broker.ModRadioPlayer
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.source.ModRadio

/** 正在让哪个音源挑歌，[modId] 为空时没有在放。[seed] 不为空时从这首开始放相近的 */
data class ModRadioState(val modId: String = "", val seed: Song? = null, val isStarting: Boolean = false)

/** 模组音源的电台，补歌、换号和用户改放别的时怎么停都和私人漫游一样 */
class ModRadioStation internal constructor(
    private val manager: ModManager, private val songs: SongBridge, player: PlayerController, dislikes: PlaybackDislikes, private val ui: CoroutineScope,
    private val onFailure: (modId: String, error: NeriException) -> Unit
) {
    /** [byScript] 是脚本打开的，不是用户点的 */
    private data class Mode(val modId: String, val seed: Song?, val byScript: Boolean = false)

    private val radio = ModRadio(manager)
    private val station: SongStation<Mode> = SongStation(
        ui, player, dislikes, { onFailure(it.modId, NeriException(ErrorKind.DISLIKED, "every song is on the disliked list")) }, ::accountOf, fetch = ::fetch
    )

    fun observe(onChange: (ModRadioState) -> Unit): Subscription = Subscription(ui.launch {
        station.state.collect { onChange(ModRadioState(it.mode?.modId.orEmpty(), it.mode?.seed, it.isStarting)) }
    })

    /** 不给 [seed] 时由平台自己选歌 */
    fun canStart(modId: String, seed: Song?): Boolean = radio.canStart(modId, seed?.let(songs::look))

    fun canStart(seed: Song): Boolean = seed.modRef?.let { canStart(it.modId, seed) } == true

    fun start(modId: String, seed: Song?) = start(Mode(modId, seed))

    private fun start(mode: Mode) {
        ui.launch {
            try {
                station.start(mode)
            } catch (error: NeriException) {
                onFailure(mode.modId, error)
            }
        }
    }

    fun start(seed: Song) {
        seed.modRef?.let { start(it.modId, seed) }
    }

    fun stop() = station.stop()

    /** 脚本自己打开和停下的，和用户在菜单里点的是同一个，所以怎么补歌、什么时候停都一样 */
    internal val scripted = object : ModRadioPlayer {
        override suspend fun start(modId: String, song: SongItem?) = withContext(ui.coroutineContext) {
            val mode = Mode(modId, song?.let { songs.song(it) ?: throw IOException(NO_SIMILAR) }, byScript = true)
            if (!canStart(modId, mode.seed)) throw IOException(if (song == null) NO_RADIO else NO_SIMILAR)
            // 从检查权限到这里，用户可能刚好收回了它
            if (accountOf(mode) == null) throw ModDeniedException(ModPermission.PlayerControl, "the radio may not start any more")
            start(mode)
        }

        /** 只停这个模组的，别的音源正在放或者正要开始的都不受影响 */
        override suspend fun stop(modId: String) = withContext(ui.coroutineContext) {
            if (station.state.value.mode?.modId == modId) station.stopExcept { it.modId != modId } else station.forget { it.modId == modId }
        }

        override suspend fun phase(modId: String): ModRadioPhase = station.state.value.let {
            if (it.mode?.modId != modId) ModRadioPhase.Off else if (it.isStarting) ModRadioPhase.Starting else ModRadioPhase.Playing
        }
    }

    /**
     * 模组停用以后返回 null，和没有登录的音源分得开。重新登录过就算换了账号，昵称一样也可能是另一个人。
     * 脚本打开的，收回播放控制的权限以后也不再往队列里放歌
     */
    private fun accountOf(mode: Mode): String? = manager.find(mode.modId)
        ?.takeIf { canStart(mode.modId, mode.seed) && (!mode.byScript || it.isGranted(ModPermission.PlayerControl)) }?.let { "account:${it.signIn}" }

    private suspend fun fetch(mode: Mode, queue: List<Song>): List<Song> = withContext(Dispatchers.Default) {
        modGuarded {
            val recent = queue.filter { it.modRef?.modId == mode.modId }.map(songs::look)
            songs.songs(radio.next(mode.modId, mode.seed?.let(songs::item), recent))
        }
    }

    internal companion object {
        private const val NO_RADIO = "the source has to be signed in and offer radio()"
        private const val NO_SIMILAR = "the source has to be signed in and offer radio() or similar()"

        /** 平台一首也没有给 */
        val NeriException.isEmptyStation: Boolean get() = kind == ErrorKind.UNAVAILABLE
    }
}
