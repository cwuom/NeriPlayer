package moe.ouom.neriplayer.ui.component.playlist.selection

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.core.player.persistence.preloadRestoredPlayerState
import moe.ouom.neriplayer.core.startup.player.PlayerPreloadedInitializer

/**
 * 刚打开应用时播放器可能还没准备好，直接放歌会让主线程去读整张旧队列，队列大的时候界面会卡住
 *
 * 所以先在后台读好，再按点击的先后一次次放进去。[prepare] 返回播放器最后有没有准备好，没有就告诉用户没放成，
 * 选中的歌都还留着；不能照样去放，那样主线程还是得等磁盘。[question] 是播放器正在问用户的话。只在主线程上用
 */
internal class SelectionQueueWait(
    private val launch: (suspend () -> Unit) -> Unit = { block ->
        AppContainer.launchBackgroundIo { withContext(Dispatchers.Main.immediate) { block() } }
    },
    private val prepare: suspend (Context) -> Boolean = ::preparePlayer,
    private val question: () -> StateFlow<Any?> = { PlayerManager.usbExclusiveLoudPlaybackConfirmationFlow }
) {
    private class Tap(val request: Any, val onFailed: () -> Unit, val add: () -> Unit)

    private val taps = mutableListOf<Tap>()

    /** 前面点的还没放进去。这时新点的也要排在后面，哪怕播放器刚刚准备好 */
    val busy: Boolean get() = taps.isNotEmpty()

    /** [request] 说的是放哪些歌、放到哪里，连着点同一个按钮只放一遍。没放成时只有最后点的那一下调用 [onFailed] */
    fun start(context: Context, request: Any, onFailed: () -> Unit, add: () -> Unit) {
        val tap = Tap(request, onFailed, add)
        // 等的时候可能退出多选又选了同一批，放好以后要退出的是后来这一次多选
        if (taps.lastOrNull()?.request == request) {
            taps[taps.lastIndex] = tap
            return
        }
        taps += tap
        if (taps.size > 1) return
        launch {
            try {
                if (prepared(context)) addInOrder() else taps.last().onFailed()
            } finally {
                taps.clear()
            }
        }
    }

    private suspend fun prepared(context: Context): Boolean = try {
        prepare(context)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w("SelectionQueue", "could not prepare the player ahead of queueing", error)
        false
    }

    private suspend fun addInOrder() {
        while (taps.isNotEmpty()) {
            awaitAnswer()
            taps.removeAt(0).add()
        }
    }

    /**
     * 往空队列里放歌就会开始播放，USB 独占时可能要先问一句音量。播放器只记得住最后问的那一次，
     * 还没有答复就接着放，前面那批就没了
     */
    private suspend fun awaitAnswer() {
        val asked = question()
        if (asked.value == null) return
        asked.first { it == null }
        // 播放器是先收起询问，再把那批歌放进队列，让它先放完
        yield()
    }
}

internal val selectionQueueWait = SelectionQueueWait()

private suspend fun preparePlayer(context: Context): Boolean {
    val initializer = PlayerPreloadedInitializer(
        app = context.applicationContext as Application,
        preloadState = { app, preferences ->
            readSavedQueue {
                preloadRestoredPlayerState(app, preferences.keepLastPlaybackProgress, preferences.keepPlaybackModeState)
            }
        }
    )
    try {
        initializer.initialize()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w("SelectionQueue", "could not start the player", error)
    }
    // 出错也再看一眼：后台读的时候，启动流程可能已经把播放器准备好了
    return PlayerManager.initialized
}

/**
 * 旧队列读不出来就再读一次，还是不行就从空队列开始
 *
 * 交给播放器自己去读，最后也是同样的结果，可它是在主线程上读
 */
internal suspend fun readSavedQueue(read: suspend () -> RestoredPlayerStatePreload): RestoredPlayerStatePreload {
    repeat(2) {
        val saved = read()
        if (saved is RestoredPlayerStatePreload.Completed) return saved
    }
    return RestoredPlayerStatePreload.Completed(null)
}
