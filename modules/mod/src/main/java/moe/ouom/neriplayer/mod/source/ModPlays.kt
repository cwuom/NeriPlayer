package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs

/** 把听过的歌记到平台的账号里。用户打开开关以后才记，而且只告诉这首歌自己的平台 */
class ModPlays(private val manager: ModManager) {
    private val calls = SourceCalls(manager)

    /** 没有人要时连播放进度都不用跟 */
    val wanted: Boolean get() = manager.mods.value.any { it.syncs(ModSync.Plays) }

    /** 没有人在等结果，失败只写进日志，也不补记：补一次就可能多算一次 */
    suspend fun report(song: SongItem, playedMs: Long, completed: Boolean) {
        val modId = ModSongRef.from(song)?.modId ?: return
        val mod = manager.find(modId)?.takeIf { it.syncs(ModSync.Plays) } ?: return
        try {
            calls.ask(mod, "played", quiet = true) {
                put("song", ModSongs.describe(song))
                put("playedMs", playedMs)
                put("completed", completed)
            }
        } catch (error: IOException) {
            manager.logs.append(modId, 'w', "played: ${error.message}")
        }
    }
}
