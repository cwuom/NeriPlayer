package moe.ouom.neriplayer.ui.component.playlist.selection

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SelectionQueueWaitTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val added = mutableListOf<String>()

    @Test
    fun `songs chosen before the player is ready are added once it is, however often the button was tapped`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val wait = wait { ready.await() }

        repeat(3) { wait.start(context, "end") { added += "end" } }
        wait.start(context, "next") { added += "next" }
        runCurrent()
        assertEquals("the old queue is still being read", emptyList<String>(), added)

        ready.complete(Unit)
        runCurrent()
        assertEquals(listOf("end", "next"), added)
    }

    @Test
    fun `a tap is not lost when the player could not be prepared, and later taps still work`() = runTest {
        val wait = wait { error("the database is broken") }

        repeat(2) {
            wait.start(context, "end") { added += "end" }
            runCurrent()
        }

        assertEquals(listOf("end", "end"), added)
    }

    private fun TestScope.wait(prepare: suspend () -> Unit) =
        SelectionQueueWait(launch = { block -> launch { block() } }, prepare = { prepare() })
}
