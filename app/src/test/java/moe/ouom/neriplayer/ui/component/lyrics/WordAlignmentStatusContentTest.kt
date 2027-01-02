package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class WordAlignmentStatusContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `the settings page shows the progress only while there is some`() {
        var status by mutableStateOf(listening(0.25f))
        val actions = ArrayList<WordAlignmentAction>()
        composeRule.setContent { WordAlignmentStatusContent(status) { actions += it } }
        composeRule.onNodeWithText(text(CoreCommonR.string.lyric_word_alignment_listening, 25)).assertIsDisplayed()
        progress().assertRangeInfoEquals(ProgressBarRangeInfo(0.25f, 0f..1f, 0))

        status = listening(0.5f)
        composeRule.waitForIdle()
        progress().assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f, 0))

        status = WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_failed, actions = listOf(WordAlignmentAction.RETRY))
        composeRule.waitForIdle()
        progress().assertDoesNotExist()
        composeRule.onNodeWithText(text(CoreCommonR.string.karaoke_download_retry)).performClick()
        composeRule.runOnIdle { assertEquals(listOf(WordAlignmentAction.RETRY), actions) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun `the settings row keeps its height while the model downloads`() {
        val setup = LyricAlignSetup(supported = true, enabled = true, install = downloading(0, total = 0))
        var status by mutableStateOf(wordAlignmentStatus(setup))
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AutoSettingSpecListItem(
                setting = AutoSettingsSchema.lyricSource.wordAlignmentEnabled,
                modifier = Modifier.testTag("row"),
                supportingContent = { WordAlignmentStatusContent(status) {} }
            )
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertTrue(rowHeight() < threeLineRow)

        val steps = listOf(0L, 512L * 1024, 1_300L * 1024, 1_900L * 1024).map { downloading(it) } + KaraokeInstallState.Installed
        val heights = steps.associateWith { install ->
            status = wordAlignmentStatus(setup.copy(install = install))
            List(60) { composeRule.mainClock.advanceTimeByFrame(); rowHeight() }.distinct()
        }

        assertTrue("$heights", heights.values.flatten().all { it < threeLineRow })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun `a description that needs more lines still gets the taller row`() {
        var status by mutableStateOf(WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_ready))
        composeRule.setContent {
            AutoSettingSpecListItem(
                setting = AutoSettingsSchema.lyricSource.wordAlignmentEnabled,
                modifier = Modifier.testTag("row"),
                supportingContent = { WordAlignmentStatusContent(status) {} }
            )
        }
        assertTrue(rowHeight() < threeLineRow)

        // 换成任意一段三行的说明就行，这里借用一条别的设置
        status = WordAlignmentStatus(CoreCommonR.string.settings_live_update_lyric_enabled_desc)
        composeRule.waitForIdle()
        assertTrue(rowHeight() >= threeLineRow)

        status = WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_ready)
        composeRule.waitForIdle()
        assertTrue(rowHeight() < threeLineRow)
    }

    /** 列表项按三行文字排版时的最低高度；两行是 72dp */
    private val threeLineRow = 88.dp

    private fun downloading(bytes: Long, total: Long = 8_700L * 1024) =
        KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, bytes, total)

    private fun rowHeight() = composeRule.onNodeWithTag("row").getUnclippedBoundsInRoot().height

    @Test
    fun `choosing files hands them to the controller`() {
        val controller = mock(LyricAlignController::class.java)
        setContentWithPicker {
            WordAlignmentStatusContent(wordAlignmentStatus(LyricAlignSetup()), rememberWordAlignmentActions(controller, enableOnImport = true) {})
        }

        composeRule.onNodeWithText(text(CoreCommonR.string.karaoke_import)).performClick()

        composeRule.runOnIdle {
            assertEquals(1, launched)
            verify(controller).importFrom(resolver, picked, true)
        }
    }

    @Test
    fun `the buttons always act on the latest controller and choices`() {
        val first = mock(LyricAlignController::class.java)
        val second = mock(LyricAlignController::class.java)
        var controller by mutableStateOf<LyricAlignController?>(null)
        var enableOnImport by mutableStateOf(true)
        var song by mutableStateOf("a")
        var recompositions by mutableIntStateOf(0)
        val recalibrated = ArrayList<String>()
        lateinit var perform: (WordAlignmentAction) -> Unit
        setContentWithPicker {
            val shown = song
            check(recompositions >= 0)
            perform = rememberWordAlignmentActions(controller, enableOnImport) { recalibrated += "$shown $it" }
        }

        composeRule.runOnIdle { perform(WordAlignmentAction.RECALIBRATE) }
        composeRule.runOnIdle { controller = first }
        composeRule.runOnIdle { perform(WordAlignmentAction.RECALIBRATE); recompositions++ }
        composeRule.runOnIdle { song = "b" }
        composeRule.runOnIdle { perform(WordAlignmentAction.RESTORE); enableOnImport = false }
        composeRule.runOnIdle { perform(WordAlignmentAction.IMPORT); controller = second }
        composeRule.runOnIdle { perform(WordAlignmentAction.IMPORT) }

        // 还没有控制器的时候按了没有用
        assertEquals(listOf("a true", "b false"), recalibrated)
        verify(first).importFrom(resolver, picked, false)
        verify(second).importFrom(resolver, picked, false)
    }

    private val picked = listOf(Uri.parse("content://files/pack.zip"))
    private val resolver get() = ApplicationProvider.getApplicationContext<Application>().contentResolver
    private var launched = 0

    /** 打开文件选择器时马上选中 [picked] */
    private fun setContentWithPicker(content: @Composable () -> Unit) {
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                launched++
                dispatchResult(requestCode, picked)
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        composeRule.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, content = content) }
    }

    private fun progress() = composeRule.onNodeWithTag("wordAlignmentProgress")

    private fun listening(progress: Float) = WordAlignmentStatus(
        CoreCommonR.string.lyric_word_alignment_listening, listOf((progress * 100).toInt()), progress
    )

    private fun text(id: Int, vararg arguments: Any) =
        ApplicationProvider.getApplicationContext<Application>().getString(id, *arguments)
}
