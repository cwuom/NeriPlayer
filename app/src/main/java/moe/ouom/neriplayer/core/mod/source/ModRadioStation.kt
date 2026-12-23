package moe.ouom.neriplayer.core.mod.source

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.roaming.NeteaseRoamingFailure
import moe.ouom.neriplayer.core.roaming.RoamingPlayerPort
import moe.ouom.neriplayer.core.roaming.RoamingState
import moe.ouom.neriplayer.core.roaming.RoamingStation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.source.ModRadio

/** 正在让哪个音源挑歌。[seed] 不为空时从这首开始放相近的 */
internal data class ModRadioMode(val modId: String, val seed: SongItem? = null)

internal typealias ModRadioState = RoamingState<ModRadioMode>

/** 模组音源的电台，补歌、换号和用户改放别的时怎么停都和私人漫游一样 */
internal class ModRadioStation(
    private val manager: ModManager, private val radio: ModRadio, private val port: RoamingPlayerPort, scope: CoroutineScope,
    onFailure: (ModRadioMode, NeteaseRoamingFailure, Throwable?) -> Unit
) {
    private var wanted: ModRadioMode? = null
    private val station: RoamingStation<ModRadioMode> = RoamingStation(
        scope, port, ::fetch, { failure, error -> wanted?.let { onFailure(it, failure, error) } }, ::accountOf
    )
    val state = station.state

    fun canStart(mode: ModRadioMode): Boolean = radio.canStart(mode.modId, mode.seed)

    fun start(mode: ModRadioMode) {
        wanted = mode
        station.start(mode)
    }

    fun stop() = station.stop()

    /** 模组停用以后返回 null，和没有登录的音源分得开。两台服务器上可能有同名的账号，所以服务器也算在里面 */
    private fun accountOf(mode: ModRadioMode): String? = manager.find(mode.modId)?.takeIf { canStart(mode) }
        ?.let { "account:${(listOf(it.accountName.orEmpty()) + it.serverHosts).joinToString("\n")}" }

    /** 刚开始时队列里还是别的歌，和这个电台无关 */
    private suspend fun fetch(mode: ModRadioMode): List<SongItem> {
        val recent = if (station.state.value.starting) emptyList() else port.queue.value.filter { ModSongRef.from(it)?.modId == mode.modId }
        return radio.next(mode.modId, mode.seed, recent)
    }
}
