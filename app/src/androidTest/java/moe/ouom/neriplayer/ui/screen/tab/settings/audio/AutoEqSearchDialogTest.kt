package moe.ouom.neriplayer.ui.screen.tab.settings.audio

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CommonR
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.withAutoEqImport
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.platform.autoeq.AutoEqRepository
import moe.ouom.neriplayer.testutil.SoftwareKeyboardRule
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.awaitAboveKeyboard
import moe.ouom.neriplayer.testutil.performNativeClick
import moe.ouom.neriplayer.ui.theme.NeriTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutoEqSearchDialogTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(context.cacheDir)
    @get:Rule val keyboard: TestRule = SoftwareKeyboardRule()
    @get:Rule val compose = createComposeRule()

    private val visible = mutableStateOf(true)
    private var sound = AudioEffectsSound()
    private val failures = AtomicInteger()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = when {
            failures.compareAndSet(1, 0) -> "invalid response"
            request.url.encodedPath.endsWith("INDEX.md") -> (1..20).joinToString("\n") {
                "- [Test HD-$it](./example/in-ear/Test%20HD-$it) by Lab $it"
            }
            else -> "Preamp: -3.3 dB\nFilter 1: ON LSC Fc 105 Hz Gain 0.5 dB Q 0.70"
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
            .message("OK").body(body.toResponseBody()).build()
    }.build()

    @Before fun requireWindow() = assumeComposeHostAvailable()

    @After
    fun shutdown() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun render(style: UiStyle) {
        val repository = AutoEqRepository(client, folder.root)
        compose.setContent {
            NeriTheme(followSystemDark = false, forceDark = style == UiStyle.Clean, dynamicColor = false,
                seedColorHex = "934F2F", uiStyle = style, animateColors = false) {
                if (visible.value) {
                    AutoEqSearchDialog(repository, "hd20", onDismiss = { visible.value = false }) {
                        sound = sound.withAutoEqImport(it)
                        visible.value = false
                    }
                }
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun searchScrollPreviewAndApply() {
        render(UiStyle.Material)
        awaitText("Lab 20")
        compose.onNodeWithText("hd20").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(CommonR.string.action_clear)).performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(16)
        compose.onNodeWithText("Lab 17").assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction())
        field.performNativeClick()
        compose.awaitAboveKeyboard(field)
        field.performTextReplacement("TEST hd-9")
        val match = compose.onNodeWithText("Lab 9")
        compose.awaitAboveKeyboard(match)
        match.performClick()
        awaitText(context.getString(AppR.string.audio_effects_autoeq_replace))
        assertEquals(AudioEffectsSound(), sound)
        compose.onNodeWithText(context.getString(CommonR.string.action_apply)).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(false, visible.value)
            assertEquals(-3.3f, sound.preampDb)
            assertEquals(105f, sound.parametricBands.single().frequencyHz)
        }
    }

    @Test
    fun retryThenReturnAndCancelWithoutChangingSound() {
        failures.set(1)
        render(UiStyle.Clean)
        val retry = context.getString(CommonR.string.action_retry)
        awaitText(retry)
        compose.onNodeWithText(retry).performClick()
        awaitText("Lab 20")
        failures.set(1)
        compose.onNodeWithText("Lab 20").performClick()
        awaitText(context.getString(AppR.string.audio_effects_autoeq_preset_error))
        compose.onNodeWithText(retry).performClick()
        awaitText(context.getString(AppR.string.audio_effects_autoeq_replace))
        compose.onNodeWithText(context.getString(CommonR.string.action_back)).performClick()
        compose.onNodeWithText("hd20").assertIsDisplayed()
        compose.onNodeWithText(context.getString(CommonR.string.action_cancel)).performClick()
        compose.runOnIdle {
            assertEquals(false, visible.value)
            assertEquals(AudioEffectsSound(), sound)
        }
    }
}
