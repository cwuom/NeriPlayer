package moe.ouom.neriplayer.core.mod.source

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModRadioPhase
import moe.ouom.neriplayer.mod.broker.ModRadioPlayer
import moe.ouom.neriplayer.mod.manifest.ModPermission

/** 脚本打开的无限漫游，和用户在菜单里点的是同一个，所以怎么补歌、什么时候停都一样 */
internal class ModStationControl(private val station: () -> ModRadioStation) : ModRadioPlayer {
    override suspend fun start(modId: String, song: SongItem?) = withContext(Dispatchers.Main) {
        val mode = ModRadioMode(modId, song, byScript = true)
        val radio = station()
        if (!radio.canStart(mode)) throw IOException(if (song == null) NO_RADIO else NO_SIMILAR)
        // 从检查权限到这里，用户可能刚好收回了它
        if (!radio.start(mode)) throw ModDeniedException(ModPermission.PlayerControl, "the radio may not start any more")
    }

    override suspend fun stop(modId: String) = withContext(Dispatchers.Main) { station().stopOf(modId) }

    override suspend fun phase(modId: String): ModRadioPhase = station().state.value.let { state ->
        when {
            state.mode?.modId != modId -> ModRadioPhase.Off
            state.starting -> ModRadioPhase.Starting
            else -> ModRadioPhase.Playing
        }
    }

    private companion object {
        const val NO_RADIO = "the source has to be signed in and offer radio()"
        const val NO_SIMILAR = "the source has to be signed in and offer radio() or similar()"
    }
}
