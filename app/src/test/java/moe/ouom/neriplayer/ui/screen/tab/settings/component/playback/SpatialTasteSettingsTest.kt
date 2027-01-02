package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.SpatialModelState
import moe.ouom.neriplayer.core.player.spatial.SpatialSong
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialWay
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h4000dp")
class SpatialTasteSettingsTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var taste by mutableStateOf(SpatialTaste())

    private var reach by mutableStateOf(SpatialReach(SpatialSong.PLACED, SpatialModelState.READY))
    private var last by mutableStateOf<SpatialLastSlider?>(SpatialLastSlider.ROOM)
    private var headphones by mutableStateOf<String?>(null)
    private var retries = 0

    private fun render(placement: Boolean) = rule.setContent {
        MaterialTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (placement) {
                    SpatialPlacementContent(taste, reach, headphones, { retries++ }) { taste = it(taste) }
                } else {
                    SpatialStrengthContent(taste, reach, last, { retries++ }) { taste = it(taste) }
                }
            }
        }
    }

    private fun text(id: Int): SemanticsNodeInteraction = rule.onNodeWithText(context.getString(id))

    /** 每个滑块从上到下的次序和页面一致 */
    private fun slide(index: Int, value: Float) {
        rule.onAllNodes(sliders)[index].performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        rule.waitForIdle()
    }

    @Test
    fun theWayIsChosenAndExplained() {
        render(placement = true)
        text(CoreCommonR.string.spatial_way_placed_desc).assertExists()
        text(CoreCommonR.string.spatial_way_plain).performClick()
        text(CoreCommonR.string.spatial_way_plain_desc).assertExists()
        rule.runOnIdle { assertEquals(SpatialWay.PLAIN, taste.way) }
        rule.onAllNodes(sliders)[0].assertIsNotEnabled()
        text(CoreCommonR.string.spatial_way_placed).performClick()
        rule.onAllNodes(sliders)[0].assertIsEnabled()
        rule.runOnIdle { assertEquals(SpatialWay.PLACED, taste.way) }
    }

    @Test
    fun everyPlacementSliderChangesItsOwnValue() {
        render(placement = true)
        slide(0, 0.5f)
        slide(1, 1.5f)
        slide(2, 0.25f)
        slide(3, 2f)
        rule.runOnIdle { assertEquals(SpatialTaste(centre = 0.5f, behind = 1.5f, drumsBehind = 0.25f, open = 2f), taste) }
    }

    /** 从 [from] 拖到 [to]，都以人为原点，1 是最外面那一圈 */
    private fun drag(from: Offset, to: Offset) {
        rule.onNodeWithTag(SPATIAL_STAGE_TAG).performTouchInput {
            val whole = (width - 54.dp.toPx()) / 2
            down(center + from * whole)
            for (step in 1..12) moveTo(center + (from + (to - from) * (step / 12f)) * whole)
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun soundsCanBeDraggedAroundTheListener() {
        render(placement = true)
        text(CoreCommonR.string.spatial_stage_hint).assertDoesNotExist()
        drag(Offset(0.37f, -0.64f), Offset(-0.1f, 0.74f))
        rule.runOnIdle { assertEquals("a finger that crosses the middle stays on its side", SpatialTaste(drumsBehind = 1f), taste) }
        drag(Offset(0f, -0.78f), Offset(0f, -0.61f))
        rule.runOnIdle { assertEquals(SpatialTaste(drumsBehind = 1f, voice = 5f), taste) }
        reach = reach.copy(song = SpatialSong.COMPUTING)
        val before = taste
        drag(Offset(0f, -0.44f), Offset(0f, -0.3f))
        rule.runOnIdle { assertEquals("nothing moves while the song is not taken apart", before, taste) }
    }

    /** 在一副耳机上打开输入框，换一副以后再确认，曾经会写进后来那副的设置 */
    @Test
    fun aNumberBeingTypedForOnePairIsNotKeptForAnother() {
        var connected by mutableStateOf(HeadphoneStatus("Enco X3", profile = null, skipped = false))
        rule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SpatialTasteOf(connected) { taste, change -> SpatialStrengthContent(taste, reach, last, {}, change) }
                }
            }
        }
        val edit = context.getString(R.string.audio_effects_input_edit)
        rule.onAllNodes(SemanticsMatcher(edit) { it.config.getOrNull(SemanticsActions.OnClick)?.label == edit })[0].performClick()
        rule.onNode(isDialog()).assertExists()
        connected = HeadphoneStatus("AirPods Pro", profile = null, skipped = false)
        rule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun theHeadphonesTheSettingsBelongToAreNamed() {
        render(placement = true)
        val named = context.getString(CoreCommonR.string.spatial_kept_for, "Enco X3")
        rule.onNodeWithText(named).assertDoesNotExist()
        headphones = "Enco X3"
        rule.onNodeWithText(named).assertExists()
    }

    @Test
    fun everySliderSaysWhatItIsFor() {
        render(placement = false)
        for (use in listOf(
            CoreCommonR.string.spatial_voice_backing_desc, CoreCommonR.string.spatial_drums_desc, CoreCommonR.string.spatial_bass_desc, CoreCommonR.string.spatial_others_desc,
            CoreCommonR.string.spatial_low_desc, CoreCommonR.string.spatial_high_desc, CoreCommonR.string.spatial_balance_desc, CoreCommonR.string.spatial_room_desc,
            CoreCommonR.string.spatial_head_desc
        )) text(use).assertExists()
    }

    @Test
    fun everyStrengthSliderChangesItsOwnValueAndAllCanBeReset() {
        render(placement = false)
        text(CoreCommonR.string.spatial_reset).assertIsNotEnabled()
        listOf(1f, -2f, 3f, -4f, 5f, -6f, 0.5f, 2f, 1.1f).forEachIndexed(::slide)
        rule.onNode(isToggleable()).performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(
                SpatialTaste(calibrate = false, voice = 1f, drums = -2f, bass = 3f, others = -4f, low = 5f, high = -6f, balance = 0.5f, room = 2f, head = 1.1f), taste
            )
        }
        text(CoreCommonR.string.spatial_reset).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(SpatialTaste(), taste) }
    }

    /** 由应用渲染时音色总是补足的，房间感和头部大小也只有这时才有；交给系统时，耳机没校准过就没有音色可调 */
    @Test
    fun theLastSliderDependsOnWhoRenders() {
        render(placement = false)
        text(CoreCommonR.string.spatial_room).assertExists()
        text(CoreCommonR.string.spatial_tone).assertDoesNotExist()
        last = SpatialLastSlider.TONE
        text(CoreCommonR.string.spatial_room).assertDoesNotExist()
        text(CoreCommonR.string.spatial_head).assertDoesNotExist()
        text(CoreCommonR.string.spatial_tone).assertExists()
        slide(7, 0.5f)
        rule.runOnIdle { assertEquals(SpatialTaste(tone = 0.5f), taste) }
        last = null
        text(CoreCommonR.string.spatial_tone).assertDoesNotExist()
        rule.onAllNodes(sliders).assertCountEquals(7)
    }

    @Test
    fun slidersThatDoNothingCannotMoveAndSayWhy() {
        render(placement = false)
        last = SpatialLastSlider.TONE
        rule.onAllNodes(sliders).assertCountEquals(8)
        for ((song, reason) in listOf(
            SpatialSong.OFF to CoreCommonR.string.spatial_song_off,
            SpatialSong.BUFFERING to CoreCommonR.string.spatial_song_buffering,
            SpatialSong.COMPUTING to CoreCommonR.string.spatial_song_computing,
            SpatialSong.UNAVAILABLE to CoreCommonR.string.spatial_song_unavailable
        )) {
            reach = reach.copy(song = song)
            text(reason).assertExists()
            for (index in 0..3) rule.onAllNodes(sliders)[index].assertIsNotEnabled()
            for (index in 4..7) rule.onAllNodes(sliders)[index].assertIsEnabled()
        }
        text(CoreCommonR.string.spatial_model_retry).assertDoesNotExist()
        reach = SpatialReach(SpatialSong.COMPUTING, SpatialModelState.FAILED)
        text(CoreCommonR.string.spatial_model_retry).performClick()
        rule.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun aWideSongMovesOnlyWhenItIsTakenApart() {
        val reach = SpatialReach(SpatialSong.WIDE, SpatialModelState.READY)
        assertEquals(listOf(false, true, false), SpatialWay.entries.map(reach::splits))
        assertEquals(CoreCommonR.string.spatial_song_plain, reach.reason(SpatialWay.AUTO))
        assertEquals(null, reach.reason(SpatialWay.PLACED))
        assertEquals(listOf(true, false, true), SpatialWay.entries.map(reach::whole))
        assertEquals(CoreCommonR.string.spatial_model_downloading, SpatialReach(SpatialSong.COMPUTING, SpatialModelState.DOWNLOADING).reason(SpatialWay.PLACED))
    }

    private companion object {
        val sliders = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
    }
}
