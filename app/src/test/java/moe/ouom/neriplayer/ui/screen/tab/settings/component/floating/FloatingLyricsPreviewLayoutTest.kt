package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_LONG_LINE_WRAP
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-w400dp-h1000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingLyricsPreviewLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `narrow three sentence preview displays every wrapped sentence and translation`() {
        showPreview()
        assertFullTextVisible()
    }

    @Test
    fun `preview shrinks and keeps all sentences visible after width and font changes`() {
        val preferences = showPreview()
        assertFullTextVisible()
        val previousHeight = composeRule.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot.height
        composeRule.runOnIdle {
            preferences.value = preferences.value.copy(fontSizeSp = 8f, maxWidthDp = 360f)
        }
        composeRule.waitForIdle()
        val nextHeight = composeRule.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot.height
        assertTrue(nextHeight < previousHeight)
        assertFullTextVisible(expectedLines = null)
    }

    @Test
    fun `scrolling preview lays out the whole current line inside the parent width`() {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(220.dp).testTag("parent")) {
                    FloatingLyricsPreview(
                        FloatingLyricsPreferences(showTranslation = true),
                        modifier = Modifier.testTag("preview")
                    )
                }
            }
        }
        val parentBounds = composeRule.onNodeWithTag("parent").fetchSemanticsNode().boundsInRoot
        val previewBounds = composeRule.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot
        assertTrue(previewBounds.left >= parentBounds.left && previewBounds.right <= parentBounds.right)
        for (resource in listOf(
            CoreCommonR.string.settings_floating_lyrics_preview_line,
            CoreCommonR.string.settings_floating_lyrics_preview_translation
        )) {
            val results = mutableListOf<TextLayoutResult>()
            composeRule.onAllNodesWithText(context.getString(resource), useUnmergedTree = true)
                .onFirst()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            assertEquals(1, layout.lineCount)
            // issue #789：旧实现把整句塞进悬浮窗宽度，第一行只排到“歌”
            val text = context.getString(resource)
            assertEquals(text.length, layout.getLineEnd(0))
        }
    }

    @Test
    fun `single lines follow the overlay placement rule`() {
        assertEquals(50, resolvePreviewLineOffsetX(lineWidth = 100, containerWidth = 200, alignmentFactor = 0.5f))
        assertEquals(100, resolvePreviewLineOffsetX(lineWidth = 100, containerWidth = 200, alignmentFactor = 1f))
        // 放不下时与悬浮窗一样从起点开始，而不是居中后两头都被裁
        assertEquals(0, resolvePreviewLineOffsetX(lineWidth = 300, containerWidth = 200, alignmentFactor = 0.5f))
    }

    @Test
    fun `three sentence scrolling preview keeps every line on one row inside the preview`() {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp)) {
                    FloatingLyricsPreview(
                        FloatingLyricsPreferences(sentenceCount = 3, showTranslation = true),
                        modifier = Modifier.testTag("preview")
                    )
                }
            }
        }
        val previewBounds = composeRule.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot
        for (resource in listOf(
            CoreCommonR.string.settings_floating_lyrics_preview_next,
            CoreCommonR.string.settings_floating_lyrics_preview_second_next
        )) {
            val node = composeRule.onAllNodesWithText(context.getString(resource), useUnmergedTree = true).onFirst()
            val results = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            assertEquals(1, results.single().lineCount)
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.top >= previewBounds.top && bounds.bottom <= previewBounds.bottom)
        }
    }

    @Test
    fun `line spacing moves rows apart but keeps the height of a sentence that fits on one row`() {
        val preferences = mutableStateOf(FloatingLyricsPreferences(
            fontSizeSp = 12f, showTranslation = false, sentenceCount = 1, longLineMode = FLOATING_LYRICS_LONG_LINE_WRAP
        ))
        val width = mutableStateOf(360.dp)
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(width.value).testTag("lines")) { FloatingLyricsLines(preferences.value) }
            }
        }
        fun heightAt(scale: Float): Float {
            composeRule.runOnIdle { preferences.value = preferences.value.copy(lineSpacingScale = scale) }
            composeRule.waitForIdle()
            return composeRule.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height
        }

        val oneRow = listOf(0.5f, 1f, 2f).map(::heightAt)
        assertEquals(oneRow[1], oneRow[0], 1f)
        assertEquals(oneRow[1], oneRow[2], 1f)

        composeRule.runOnIdle {
            width.value = 80.dp
            preferences.value = preferences.value.copy(fontSizeSp = 24f)
        }
        val wrapped = listOf(0.5f, 1f, 2f).map(::heightAt)
        assertTrue("tighter rows: $wrapped", wrapped[0] < wrapped[1])
        assertTrue("wider rows: $wrapped", wrapped[2] > wrapped[1])
    }

    @Test
    @Config(qualifiers = "en-w1200dp-h1000dp")
    fun `line spacing keeps the height of one row at every text size`() {
        // 系统大字体下 sp 到像素不是等比换算
        RuntimeEnvironment.setFontScale(1.5f)
        val preferences = mutableStateOf(FloatingLyricsPreferences(
            showTranslation = false, sentenceCount = 1, longLineMode = FLOATING_LYRICS_LONG_LINE_WRAP
        ))
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.testTag("lines")) { FloatingLyricsLines(preferences.value) }
            }
        }
        for (fontSize in listOf(12f, 20f, 32f)) {
            val heights = listOf(0.5f, 1f, 2f).map { scale ->
                composeRule.runOnIdle {
                    preferences.value = preferences.value.copy(fontSizeSp = fontSize, lineSpacingScale = scale)
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("lines").fetchSemanticsNode().size.height
            }
            assertEquals("$fontSize sp: $heights", 1, heights.distinct().size)
        }
    }

    private fun showPreview() = mutableStateOf(FloatingLyricsPreferences(
        fontSizeSp = 32f,
        maxWidthDp = 80f,
        sentenceCount = 3,
        showTranslation = true,
        longLineMode = FLOATING_LYRICS_LONG_LINE_WRAP,
        positionY = 1f
    )).also { preferences ->
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.5f)) {
                MaterialTheme {
                    Box(Modifier.width(220.dp).verticalScroll(rememberScrollState())) {
                        FloatingLyricsPreview(preferences.value, modifier = Modifier.testTag("preview"))
                    }
                }
            }
        }
    }

    private fun assertFullTextVisible(expectedLines: Int? = 3) {
        val previewBounds = composeRule.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot
        for (resource in listOf(
            CoreCommonR.string.settings_floating_lyrics_preview_line,
            CoreCommonR.string.settings_floating_lyrics_preview_translation,
            CoreCommonR.string.settings_floating_lyrics_preview_next,
            CoreCommonR.string.settings_floating_lyrics_preview_second_next
        )) {
            val node = composeRule.onNodeWithText(context.getString(resource), useUnmergedTree = true)
            node.assertIsDisplayed()
            val results = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            expectedLines?.let { assertEquals(it, layout.lineCount) }
            assertTrue(layout.size.height > 0)
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.height + 1f >= layout.size.height)
            assertTrue(bounds.top >= previewBounds.top)
            assertTrue(bounds.bottom <= previewBounds.bottom)
        }
    }
}
