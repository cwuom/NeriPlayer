package moe.ouom.neriplayer.ui.component.playlist.selection

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.startup.player.PlayerPreloadedInitializer

/**
 * 刚打开应用时播放器可能还没准备好，直接放歌会让主线程去读整张旧队列，队列大的时候界面会卡住
 *
 * 所以先在后台读好再放。点下去的这一下不会丢：准备不成也照样放一次，由播放器自己再试
 */
internal class SelectionQueueWait(
    private val launch: (suspend () -> Unit) -> Unit = { block ->
        AppContainer.launchBackgroundIo { withContext(Dispatchers.Main.immediate) { block() } }
    },
    private val prepare: suspend (Context) -> Unit = { context ->
        PlayerPreloadedInitializer(context.applicationContext as Application).initialize()
    }
) {
    private var waiting: Any? = null

    /** 只在主线程上用。[request] 说的是放哪些歌、放到哪里，等的时候又点了同一个按钮不会再放一遍 */
    fun start(context: Context, request: Any, add: () -> Unit) {
        if (waiting == request) return
        waiting = request
        launch {
            try {
                prepare(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w("SelectionQueue", "could not prepare the player ahead of queueing", error)
            } finally {
                if (waiting == request) waiting = null
            }
            add()
        }
    }
}

internal val selectionQueueWait = SelectionQueueWait()
