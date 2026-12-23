package moe.ouom.neriplayer.core.mod

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.broker.ModDialog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class AppModScreenTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val screen = AppModScreen(context)
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun shown() = screen.ask.value

    @Test
    fun oneDialogAtATime() = runTest(dispatcher) {
        val first = async { screen.ask("a", ModDialog("first")) }
        val second = async { screen.ask("b", ModDialog("second")) }
        assertEquals("a" to "first", shown()?.let { it.modName to it.dialog.title })
        shown()?.reply(JsonPrimitive(1))
        assertEquals(JsonPrimitive(1), first.await())
        assertEquals("b" to "second", shown()?.let { it.modName to it.dialog.title })
        shown()?.reply(null)
        assertNull(second.await())
        assertNull(shown())
    }

    @Test
    fun aDialogLeavesWithItsMod() = runTest(dispatcher) {
        val asking = async { screen.ask("a", ModDialog("first")) }
        asking.cancel()
        assertNull(shown())
    }

    @Test
    fun aPageOpensOnlyAfterTheAddressWasSeen() = runTest(dispatcher) {
        val address = "https://example.org/a?b=1"
        val refused = async { screen.open("a", address) }
        assertEquals("the whole address is shown", address, shown()?.dialog?.message)
        shown()?.reply(null)
        assertFalse(refused.await())
        assertNull(shadowOf(context).nextStartedActivity)
        val agreed = async { screen.open("a", address) }
        shown()?.reply(JsonPrimitive(true))
        assertTrue(agreed.await())
        val intent = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW to address, intent.action to intent.dataString)
    }
}
