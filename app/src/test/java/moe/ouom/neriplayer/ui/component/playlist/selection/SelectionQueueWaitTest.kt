package moe.ouom.neriplayer.ui.component.playlist.selection

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SelectionQueueWaitTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val added = mutableListOf<String>()
    private var failures = 0
    private val mainScope = CoroutineScope(Dispatchers.Main.immediate)

    @After
    fun stopWaiting() = mainScope.cancel()

    @Test
    fun `songs chosen before the player is ready are added once it is, however often the button was tapped`() = runTest {
        val ready = CompletableDeferred<Boolean>()
        val wait = wait { ready.await() }

        repeat(3) { wait.tap("end") }
        wait.tap("next")
        runCurrent()
        assertEquals("the old queue is still being read", emptyList<String>(), added)

        ready.complete(true)
        runCurrent()
        assertEquals(listOf("end", "next"), added)
        assertEquals(0, failures)
    }

    /** 等的时候退出多选，又选了同一批再点一次：歌只放一遍，但要退出的是后来那一次多选 */
    @Test
    fun `the same songs chosen again while waiting are added once, for the newer selection`() = runTest {
        val ready = CompletableDeferred<Boolean>()
        val wait = wait { ready.await() }

        wait.tap("next")
        listOf("first selection", "second selection").forEach { selection ->
            wait.start(context, request = "end", onFailed = { failures++ }) { added += selection }
        }
        ready.complete(true)
        runCurrent()

        assertEquals(listOf("next", "second selection"), added)
    }

    /** 每次点击各读各的话，后点的可能先读完 */
    @Test
    fun `songs are added in the order of the taps, whichever read would finish first`() = runTest {
        val reads = List(3) { CompletableDeferred<Boolean>() }
        val started = reads.iterator()
        val wait = wait { started.next().await() }

        listOf("end", "next", "end").forEach { wait.tap(it) }
        runCurrent()
        reads[2].complete(true)
        reads[1].complete(true)
        runCurrent()
        assertEquals("nothing may overtake the first tap", emptyList<String>(), added)

        reads[0].complete(true)
        runCurrent()
        assertEquals(listOf("end", "next", "end"), added)
    }

    /** 播放器也可能被启动流程先准备好，这时新点的不能插到还在等的前面 */
    @Test
    fun `later taps know that earlier ones are still waiting`() = runTest {
        val ready = CompletableDeferred<Boolean>()
        val wait = wait { ready.await() }
        assertFalse(wait.busy)

        wait.tap("end")
        assertTrue(wait.busy)

        ready.complete(true)
        runCurrent()
        assertFalse(wait.busy)
    }

    /** 没准备好时去放，主线程就得自己去读旧队列；悄悄不放，用户又不知道 */
    @Test
    fun `the user is told once when the player could not be prepared, and later taps still work`() = runTest {
        val answers = ArrayDeque<() -> Boolean>(listOf({ error("the database is broken") }, { false }, { true }))
        val wait = wait { answers.removeFirst()() }

        wait.tap("end")
        wait.tap("next")
        runCurrent()
        assertEquals(emptyList<String>(), added)
        assertEquals(1, failures)

        wait.tap("end")
        runCurrent()
        assertEquals(emptyList<String>(), added)
        assertEquals(2, failures)

        wait.tap("end")
        runCurrent()
        assertEquals(listOf("end"), added)
    }

    @Test
    fun `an old queue that cannot be read is never left to the main thread`() = runTest {
        var reads = 0
        val broken = readSavedQueue {
            reads++
            RestoredPlayerStatePreload.NeedsFallback
        }
        assertEquals("the player starts with an empty queue", RestoredPlayerStatePreload.Completed(null), broken)
        assertEquals(2, reads)

        val readable = RestoredPlayerStatePreload.Completed(null)
        val answers = ArrayDeque(listOf(RestoredPlayerStatePreload.NeedsFallback, readable))
        assertSame("a passing problem is over the second time", readable, readSavedQueue { answers.removeFirst() })
    }

    @Test
    fun `every batch ends up in the queue when the first one makes the player ask about the volume`() {
        val player = AskingPlayer()
        tapTwiceBeforeItIsReady(player)

        player.answer(yes = true)
        ShadowLooper.idleMainLooper()

        assertEquals(listOf("end", "next"), player.queue)
        assertNull("the user has answered already", player.question.value)
    }

    @Test
    fun `saying no to the volume question does not drop the batch after it`() {
        val player = AskingPlayer()
        tapTwiceBeforeItIsReady(player)

        player.answer(yes = false)
        ShadowLooper.idleMainLooper()
        player.answer(yes = true)
        ShadowLooper.idleMainLooper()

        assertEquals(listOf("next"), player.queue)
    }

    /** 和应用里一样跑在主线程上，这样询问一收起来，等着的那一批马上就会往下走 */
    private fun tapTwiceBeforeItIsReady(player: AskingPlayer) {
        val ready = CompletableDeferred<Boolean>()
        val wait = SelectionQueueWait(
            launch = { block -> mainScope.launch { block() } },
            prepare = { ready.await() },
            question = { player.question }
        )
        listOf("end", "next").forEach { songs -> wait.start(context, songs, onFailed = { failures++ }) { player.add(songs) } }
        ready.complete(true)
        ShadowLooper.idleMainLooper()
    }

    /** USB 独占时，空队列开始播放前先问音量，而且只记得住最后问的那一次 */
    private class AskingPlayer {
        val question = MutableStateFlow<String?>(null)
        val queue = mutableListOf<String>()

        fun add(songs: String) {
            if (queue.isEmpty()) question.value = songs else queue += songs
        }

        fun answer(yes: Boolean) {
            val songs = checkNotNull(question.value)
            question.value = null
            if (yes) queue += songs
        }
    }

    private fun SelectionQueueWait.tap(button: String) =
        start(context, request = button, onFailed = { failures++ }) { added += button }

    private fun TestScope.wait(prepare: suspend () -> Boolean) = SelectionQueueWait(
        launch = { block -> launch { block() } }, prepare = { prepare() }, question = { MutableStateFlow(null) }
    )
}
