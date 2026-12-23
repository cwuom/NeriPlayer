package moe.ouom.neriplayer.ui.screen.mod.page

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.keepModCrashClues
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageGuardTest {
    @get:Rule
    val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val written = File(app.filesDir, "mods/running.json")
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun watch() {
        scope.launch { keepModCrashClues(app) }
    }

    @After
    fun stop() = scope.cancel()

    /** 和模组无关的错误。这个测试自己也在画模组内容的包里，所以不带调用过程 */
    private val elsewhere = IllegalStateException("x").apply { stackTrace = emptyArray() }

    /** 只有崩溃的那一刻才写界面上有谁，这里借它看一眼 */
    private fun cluesAfter(error: Throwable): String {
        ModCrashWatch.crashed(error, onMain = true)
        return if (written.exists()) written.readText() else ""
    }

    @Test
    fun theSizeStaysAndTheModIsRememberedWhileShown() {
        var shown by mutableStateOf("a.b")
        rule.setContent {
            if (shown.isNotEmpty()) Box(Modifier.modContent(shown).size(30.dp, 20.dp).testTag("content"))
        }
        rule.onNodeWithTag("content").assertWidthIsEqualTo(30.dp).assertHeightIsEqualTo(20.dp)
        shown = "c.d"
        rule.waitForIdle()
        assertEquals("""{"active":{"view":["c.d"]},"onMain":true,"message":"IllegalStateException: x"}""", cluesAfter(elsewhere))
        watch()
        shown = ""
        rule.waitForIdle()
        assertEquals("", cluesAfter(elsewhere))
    }

    @Test
    fun anErrorWhileMeasuringPassesThroughWithTheName() {
        val error = IllegalStateException("measure")
        val thrown = assertThrows(IllegalStateException::class.java) {
            rule.setContent { Box(Modifier.modContent("a.b").layout { _, _ -> throw error }) }
            rule.waitForIdle()
        }
        assertEquals("a.b", thrownBy(thrown))
    }

    @Test
    fun anErrorWhileDrawingPassesThroughWithTheName() {
        val error = IllegalStateException("draw")
        rule.setContent { Box(Modifier.modContent("a.b").size(10.dp).drawBehind { throw error }) }
        val view = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val canvas = Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))
        val thrown = assertThrows(IllegalStateException::class.java) { rule.runOnUiThread { view.draw(canvas) } }
        assertEquals("a.b", thrownBy(thrown))
    }

    private fun thrownBy(error: Throwable) = Regex("\"thrownBy\":\"([^\"]*)\"").find(cluesAfter(error))?.groupValues?.get(1)
}
