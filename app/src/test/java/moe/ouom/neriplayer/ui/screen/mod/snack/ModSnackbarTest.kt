package moe.ouom.neriplayer.ui.screen.mod.snack

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.AppModSnackbars
import moe.ouom.neriplayer.core.mod.ModConsentAsk
import moe.ouom.neriplayer.mod.broker.ModSnackbar
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import moe.ouom.neriplayer.mod.broker.ModSnackbarTone
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarTestTag
import moe.ouom.neriplayer.ui.feedback.SnackbarChrome
import moe.ouom.neriplayer.ui.screen.mod.ModConsentDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
class ModSnackbarTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val snackbars = AppModSnackbars({ true }, patience = { _, _ -> 60_000L })
    private val native = SnackbarHostState()
    private var dialogOpen by mutableStateOf(false)
    private var question by mutableStateOf<ModConsentAsk?>(null)
    private var playing by mutableStateOf(false)
    private var tray by mutableStateOf(0.dp)

    private fun show() {
        rule.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    SnackbarChrome(bottom = 140.dp, start = 0.dp, tray = { tray }) { playing }
                    NeriSnackbarHost(native, Modifier.align(Alignment.BottomCenter), bottomPadding = 140.dp)
                }
                ModSnackbarLayer(snackbars)
                if (dialogOpen) DensityScaledAlertDialog({ dialogOpen = false }, confirmButton = { Text("好") }, title = { Text("弹窗") })
                question?.let { ModConsentDialog(it) }
            }
        }
        rule.waitForIdle()
    }

    private fun send(snackbar: ModSnackbar): Deferred<ModSnackbarEnd> =
        GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { snackbars.show("小助手", snackbar) }.also { rule.waitForIdle() }

    private fun card() = rule.onNodeWithTag(MOD_SNACKBAR_TAG)
    private fun shown() = rule.onAllNodesWithTag(MOD_SNACKBAR_TAG).fetchSemanticsNodes().size
    private fun ended(end: Deferred<ModSnackbarEnd>): ModSnackbarEnd {
        val deadline = System.nanoTime() + 5_000_000_000L
        rule.waitForIdle()
        while (!end.isCompleted) {
            check(System.nanoTime() < deadline) { "the snackbar never ended" }
            Thread.sleep(10)
            rule.waitForIdle()
        }
        return end.getCompleted()
    }

    /** 离主界面底边多远 */
    private fun lift(tag: String): Float {
        val root = rule.activity.window.decorView.height
        return rule.onNodeWithTag(tag).fetchSemanticsNode().let { (root - it.positionOnScreen.y - it.size.height) / rule.density.density }
    }

    @Test
    fun itNamesTheModAndTellsHowItEnded() {
        show()
        val action = send(ModSnackbar("已移出 3 首", action = "撤销", tone = ModSnackbarTone.Success))
        rule.onNodeWithText("小助手: 已移出 3 首").assertIsDisplayed()
        card().assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        rule.onNodeWithText("撤销").performClick()
        assertEquals(ModSnackbarEnd.Action, ended(action))
        rule.waitUntil { shown() == 0 }

        val swipes = listOf<androidx.compose.ui.test.TouchInjectionScope.() -> Unit>({ swipeRight() }, { swipeDown(startY = 0f, endY = height * 2f) })
        for (swipe in swipes) {
            val swiped = send(ModSnackbar("一行"))
            card().performTouchInput(swipe)
            assertEquals(ModSnackbarEnd.Dismissed, ended(swiped))
        }
        val touched = send(ModSnackbar("一行", tone = ModSnackbarTone.Error))
        card().performTouchInput { swipeRight(endX = left + 60f, durationMillis = 1_000L) }
        rule.waitForIdle()
        assertFalse("a small push springs back", touched.isCompleted)
        card().performSemanticsAction(SemanticsActions.Dismiss)
        assertEquals("a screen reader can close it", ModSnackbarEnd.Dismissed, ended(touched))
    }

    @Test
    fun itMakesRoomForTheSnackbarsOfTheApp() {
        show()
        send(ModSnackbar("模组的"))
        assertEquals("just above the mini player, the padding of the card included", 152f, lift(MOD_SNACKBAR_TAG), 1.5f)
        tray = 68.dp
        rule.waitForIdle()
        assertEquals("above the tray of a selection", 220f, lift(MOD_SNACKBAR_TAG), 1.5f)
        tray = 0.dp
        rule.waitForIdle()
        val shown = GlobalScope.launch(start = CoroutineStart.UNDISPATCHED) { native.showSnackbar("应用的", duration = SnackbarDuration.Indefinite) }
        rule.waitForIdle()
        rule.onNodeWithText("应用的").assertIsDisplayed()
        val height = rule.onNodeWithTag(NeriSnackbarTestTag).fetchSemanticsNode().size.height / rule.density.density
        assertTrue("both can be read", lift(MOD_SNACKBAR_TAG) >= lift(NeriSnackbarTestTag) + height)
        native.currentSnackbarData?.dismiss()
        rule.waitUntil { native.currentSnackbarData == null }
        rule.waitForIdle()
        assertEquals(152f, lift(MOD_SNACKBAR_TAG), 1.5f)
        playing = true
        rule.waitForIdle()
        assertEquals("the player covers the bars", 12f, lift(MOD_SNACKBAR_TAG), 1.5f)
        shown.cancel()
    }

    @Test
    fun itFollowsTheTopWindowButNeverAPermissionQuestion() {
        show()
        dialogOpen = true
        rule.waitForIdle()
        val end = send(ModSnackbar("在弹窗上面", action = "好的"))
        assertEquals("drawn once", 1, shown())
        assertTrue("in a window of its own", card().fetchSemanticsNode().root !== rule.onNodeWithText("弹窗").fetchSemanticsNode().root)
        dialogOpen = false
        rule.waitForIdle()
        assertEquals("back on the page", 1, shown())
        question = ModConsentAsk(
            ModConsent(InstalledMod(ModManifest("a.b", ModKind.Neri, "小助手"), ""), ModWish.Permission(ModPermission.Volume), "", false)
        )
        rule.waitForIdle()
        assertEquals(0, shown())
        question = null
        rule.waitForIdle()
        rule.onNodeWithText("好的").performClick()
        assertEquals(ModSnackbarEnd.Action, ended(end))
    }

    @Test
    fun whatCountsAsPushedAway() {
        val size = Size(800f, 100f)
        fun leaves(x: Float, y: Float, vx: Float = 0f, vy: Float = 0f) = snackLeaves(Offset(x, y), Offset(vx, vy), size, flick = 1_000f)
        assertEquals(listOf(true, true, true), listOf(leaves(300f, 0f), leaves(-300f, 0f), leaves(0f, 60f)))
        assertEquals(listOf(true, true, true), listOf(leaves(30f, 0f, vx = 1_500f), leaves(-30f, 0f, vx = -1_500f), leaves(0f, 5f, vy = 1_500f)))
        assertEquals("thrown back or too little", listOf(false, false, false), listOf(leaves(100f, 20f), leaves(100f, 0f, vx = -1_500f), leaves(0f, -40f, vy = -1_500f)))
        assertEquals(Offset(-800f, 10f), snackExit(Offset(-300f, 10f), Offset.Zero, size))
        assertEquals(Offset(800f, 10f), snackExit(Offset(300f, 10f), Offset.Zero, size))
        assertEquals(Offset(5f, 200f), snackExit(Offset(5f, 60f), Offset.Zero, size))
    }
}
