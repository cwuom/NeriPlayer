package moe.ouom.neriplayer.ui.component.lyrics.card

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardAlign
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardRatio
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h900dp-mdpi")
class LyricCardDesignerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var stored by mutableStateOf(LyricCardStyle())
    private val shared = mutableListOf<Bitmap>()
    private var backs = 0
    private var open by mutableStateOf(true)

    private fun content(lines: Int) = LyricCardContent("Song", "Artist", List(lines) { LyricCardLine("A line", "一句") })

    private fun show(twoPane: Boolean = false, failShare: Boolean = false, lines: Int = 1) = composeRule.setContent {
        if (open) LyricCardDesigner(
            content = content(lines),
            coverUrl = null,
            initialStyle = stored,
            maxHeight = 720.dp,
            twoPane = twoPane,
            onStyleChange = { stored = it },
            onShare = { if (failShare) error("no app") else shared += it },
            onBack = { backs++ }
        )
    }

    private fun text(id: Int) = context.getString(id)

    private fun tap(id: Int) = composeRule.onNodeWithText(text(id)).performScrollTo().performClick()

    private fun awaitStored(expected: LyricCardStyle) {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.waitForIdle()
        assertEquals(expected, stored)
    }

    private fun button(id: Int) = composeRule.onNode(hasText(text(id)) and hasClickAction() and isEnabled())

    private fun awaitButton(id: Int) = composeRule.waitUntil(20_000L) {
        ShadowLooper.idleMainLooper()
        composeRule.onAllNodes(hasText(text(id)) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun `a change made right before leaving is kept`() {
        show()
        val letter = composeRule.onNodeWithText(text(CoreCommonR.string.lyric_card_theme_letter)).performScrollTo()
        composeRule.waitForIdle()
        // 停住时钟，延时保存就不会先发生；滚动要在这之前做完，它靠时钟推进
        composeRule.mainClock.autoAdvance = false
        letter.performClick()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(LyricCardStyle(), stored)

        // 时钟停着时没人替它通知界面，不自己发的话这几帧里页面可能还没关
        composeRule.runOnUiThread {
            open = false
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(LyricCardTheme.LETTER, stored.theme)
    }

    @Test
    fun `choices are remembered and can be reset`() {
        show()
        tap(CoreCommonR.string.lyric_card_theme_letter)
        composeRule.onNodeWithText(text(CoreCommonR.string.lyric_card_theme_letter)).assertIsSelected()
        composeRule.onNodeWithText("3:4").performScrollTo().performClick()
        tap(CoreCommonR.string.lyric_card_align_start)
        tap(CoreCommonR.string.lyric_card_show_translation)
        awaitStored(
            LyricCardStyle(
                theme = LyricCardTheme.LETTER,
                ratio = LyricCardRatio.PORTRAIT,
                align = LyricCardAlign.START,
                showTranslation = false
            )
        )

        composeRule.onNodeWithText(text(CoreCommonR.string.toolbar_reset)).performClick()
        awaitStored(LyricCardStyle())
        composeRule.onNodeWithText(text(CoreCommonR.string.toolbar_reset)).assertDoesNotExist()
    }

    @Test
    fun `a preset colour is used and the picture colour takes it back`() {
        show()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_card_color_value, "3F6F8F"))
            .performScrollTo().performClick()
        awaitStored(LyricCardStyle(colorHex = "3F6F8F"))

        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.lyric_card_color_auto)).performScrollTo().performClick()
        awaitStored(LyricCardStyle())
    }

    @Test
    fun `sharing hands over a full size picture`() {
        show(twoPane = true)
        awaitButton(CoreCommonR.string.action_share)
        button(CoreCommonR.string.action_share).performClick()
        composeRule.waitUntil(20_000L) {
            ShadowLooper.idleMainLooper()
            shared.isNotEmpty()
        }

        assertEquals(1440, shared.single().width)
    }

    @Test
    fun `a failed share is explained in place`() {
        show(failShare = true)
        awaitButton(CoreCommonR.string.action_share)
        button(CoreCommonR.string.action_share).performClick()

        composeRule.waitUntil(20_000L) {
            ShadowLooper.idleMainLooper()
            composeRule.onAllNodes(hasText(text(CoreCommonR.string.lyric_share_card_failed))).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitText(id: Int) = composeRule.waitUntil(20_000L) {
        ShadowLooper.idleMainLooper()
        composeRule.onAllNodes(hasText(text(id))).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun `a square card that had to grow says so and can be shared`() {
        stored = LyricCardStyle(ratio = LyricCardRatio.SQUARE)
        show(lines = 30)
        awaitText(CoreCommonR.string.lyric_card_grown)

        button(CoreCommonR.string.action_share).assertExists()
    }

    @Test
    fun `lyrics too long for any card are refused instead of cut`() {
        show(lines = 400)
        awaitText(CoreCommonR.string.lyric_card_too_long)

        button(CoreCommonR.string.action_share).assertDoesNotExist()
        button(CoreCommonR.string.lyric_card_save).assertDoesNotExist()
    }

    private fun click(id: Int) = requireNotNull(
        composeRule.onNodeWithText(text(id)).fetchSemanticsNode().config[SemanticsActions.OnClick].action
    )

    @Test
    fun `a picture that no longer fits after the last change is not handed over`() {
        val bare = LyricCardAssets(null, null)
        val plain = LyricCardStyle(showTranslation = false)
        val lines = (20..400 step 10).first { lines ->
            renderLyricCard(content(lines), plain.copy(showTranslation = true), bare, 36).cut
        }
        assertFalse(renderLyricCard(content(lines), plain, bare, 36).cut)
        stored = plain
        show(lines = lines)
        awaitButton(CoreCommonR.string.action_share)

        // 两下点在同一帧里：分享时预览和按钮都还停在放得下的那一版
        val translate = click(CoreCommonR.string.lyric_card_show_translation)
        val share = click(CoreCommonR.string.action_share)
        composeRule.runOnUiThread {
            translate()
            share()
        }

        awaitText(CoreCommonR.string.lyric_card_too_long)
        // 图片排队画，轮到这一张时前面要导出的已经画完
        runBlocking { drawCard(content(1), plain, bare, 36) }
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()
        assertEquals(emptyList<Bitmap>(), shared)
    }

    @Test
    fun `back leaves the designer`() {
        show()
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_back)).performClick()

        assertEquals(1, backs)
    }
}
