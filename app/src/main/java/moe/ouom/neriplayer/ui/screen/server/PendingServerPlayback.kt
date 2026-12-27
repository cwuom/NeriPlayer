package moe.ouom.neriplayer.ui.screen.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

private val USER_CHOICES = setOf("PLAY_PLAYLIST", "PLAY_FROM_QUEUE")

/**
 * 用户自己点了歌，等着的播放见到就该放弃。切到下一首、上一首不算：
 * 那只是在原来的队列里走，刚点过的播放还是要来
 */
internal fun Flow<PlaybackCommand>.userChoices(): Flow<PlaybackCommand> =
    filter { it.source == PlaybackCommandSource.LOCAL && it.type in USER_CHOICES }

/**
 * 要等服务器回答才能开始的播放，各个页面共用一份，点过之后离开页面也会播放
 *
 * 新的请求顶掉旧的；等待期间用户自己点了别的歌（见 [userChoices]），迟到的结果就不再播放
 */
internal class PendingServerPlayback(private val scope: CoroutineScope, private val commands: Flow<PlaybackCommand>) {
    private var request: Job? = null

    /** [action] 负责取数据、播放和提示失败；被顶掉时直接取消 */
    fun start(action: suspend () -> Unit) {
        request?.cancel()
        request = scope.launch {
            val waiting = launch { action() }
            val userChoice = launch {
                commands.userChoices().first()
                waiting.cancel()
            }
            waiting.join()
            userChoice.cancel()
        }
    }

    companion object {
        val shared by lazy(LazyThreadSafetyMode.NONE) { PendingServerPlayback(MainScope(), PlayerManager.playbackCommandFlow) }
    }
}
