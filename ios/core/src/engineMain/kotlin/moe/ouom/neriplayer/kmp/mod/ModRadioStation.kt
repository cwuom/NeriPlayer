package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.app.SongStation
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.source.ModRadio

/** 正在让哪个音源挑歌，[modId] 为空时没有在放。[seed] 不为空时从这首开始放相近的 */
data class ModRadioState(val modId: String = "", val seed: Song? = null, val isStarting: Boolean = false)

/** 模组音源的电台，补歌、换号和用户改放别的时怎么停都和私人漫游一样 */
class ModRadioStation internal constructor(
    private val manager: ModManager, private val songs: SongBridge, player: PlayerController, private val ui: CoroutineScope,
    private val onFailure: (modId: String, error: NeriException) -> Unit
) {
    private data class Mode(val modId: String, val seed: Song?)

    private val radio = ModRadio(manager)
    private val station = SongStation(ui, player, ::accountOf, ::fetch)

    fun observe(onChange: (ModRadioState) -> Unit): Subscription = Subscription(ui.launch {
        station.state.collect { onChange(ModRadioState(it.mode?.modId.orEmpty(), it.mode?.seed, it.isStarting)) }
    })

    /** 不给 [seed] 时由平台自己选歌 */
    fun canStart(modId: String, seed: Song?): Boolean = radio.canStart(modId, seed?.let(songs::look))

    fun canStart(seed: Song): Boolean = seed.modRef?.let { canStart(it.modId, seed) } == true

    fun start(modId: String, seed: Song?) {
        ui.launch {
            try {
                station.start(Mode(modId, seed))
            } catch (error: NeriException) {
                onFailure(modId, error)
            }
        }
    }

    fun start(seed: Song) {
        seed.modRef?.let { start(it.modId, seed) }
    }

    fun stop() = station.stop()

    /** 模组停用以后返回 null，和没有登录的音源分得开。两台服务器上可能有同名的账号，所以服务器也算在里面 */
    private fun accountOf(mode: Mode): String? = manager.find(mode.modId)?.takeIf { canStart(mode.modId, mode.seed) }
        ?.let { (listOf(it.accountName.orEmpty()) + it.serverHosts).joinToString("\n") }

    private suspend fun fetch(mode: Mode, queue: List<Song>): List<Song> = withContext(Dispatchers.Default) {
        modGuarded {
            val recent = queue.filter { it.modRef?.modId == mode.modId }.map(songs::look)
            songs.songs(radio.next(mode.modId, mode.seed?.let(songs::item), recent))
        }
    }

    internal companion object {
        /** 平台一首也没有给 */
        val NeriException.isEmptyStation: Boolean get() = kind == ErrorKind.UNAVAILABLE
    }
}
