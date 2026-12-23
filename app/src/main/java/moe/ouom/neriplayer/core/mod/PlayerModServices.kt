package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.runtime.ModHooks
import moe.ouom.neriplayer.ui.feedback.AppFeedback

/** 播放器只允许在主线程操作 */
internal object PlayerModServices : ModHostServices {
    override suspend fun currentTrack(): JsonElement = playerState(
        PlayerManager.currentSongFlow.value, PlayerManager.isPlayingFlow.value, PlayerManager.playbackPositionFlow.value
    )

    override suspend fun play() = onMain { PlayerManager.play() }
    override suspend fun pause() = onMain { PlayerManager.pause() }
    override suspend fun next() = onMain { PlayerManager.next() }
    override suspend fun previous() = onMain { PlayerManager.previous() }
    override suspend fun seekTo(positionMs: Long) = onMain { PlayerManager.seekTo(positionMs) }

    /** 带上模组名，用户才知道这句话不是应用说的 */
    override fun showToast(modName: String, message: String) = AppFeedback.show(message = "$modName: $message")

    private suspend inline fun onMain(crossinline action: () -> Unit) = withContext(Dispatchers.Main) { action() }
}

internal fun playerState(song: SongItem?, playing: Boolean, positionMs: Long): JsonElement = buildJsonObject {
    put("song", song?.let(ModSongs::describe) ?: JsonNull)
    put("playing", playing)
    put("positionMs", positionMs)
}

/** 只跟随切歌和播放状态，不转发进度：每秒几次的跨进程消息会一直占着后台 */
internal suspend fun reportPlayerEvents(hooks: ModHooks): Unit = coroutineScope {
    launch {
        PlayerManager.currentSongFlow.distinctUntilChangedBy { it?.stableKey() }.drop(1).collect { song ->
            hooks.emit(ModHook.TrackChanged) { playerState(song, PlayerManager.isPlayingFlow.value, 0L) }
        }
    }
    launch {
        PlayerManager.isPlayingFlow.drop(1).collect { playing ->
            hooks.emit(ModHook.StateChanged) {
                playerState(PlayerManager.currentSongFlow.value, playing, PlayerManager.playbackPositionFlow.value)
            }
        }
    }
}
