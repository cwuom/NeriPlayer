package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.app.Application
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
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
    fun `wrapped preview with short lyrics keeps each line height and scales only the row gap`() {
        val preferences = mutableStateOf(FloatingLyricsPreferences(
            fontSizeSp = 16f, showTranslation = true, sentenceCount = 1,
            longLineMode = FLOATING_LYRICS_LONG_LINE_WRAP
        ))
        composeRule.setContent {
            MaterialTheme { FloatingLyricsLines(preferences.value, Modifier.width(360.dp)) }
        }
        val lyric = composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_floating_lyrics_preview_line))
        val translation = composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_floating_lyrics_preview_translation))
        val defaultLyric = lyric.fetchSemanticsNode().boundsInRoot
        val defaultTranslation = translation.fetchSemanticsNode().boundsInRoot
        val translationLayout = previewTextLayout(CoreCommonR.string.settings_floating_lyrics_preview_translation)
        assertEquals(1, previewTextLayout(CoreCommonR.string.settings_floating_lyrics_preview_line).lineCount)
        assertEquals(1, translationLayout.lineCount)
        val fontSizePx = with(translationLayout.layoutInput.density) {
            translationLayout.layoutInput.style.fontSize.toPx()
        }
        val metrics = Paint().apply {
            textSize = fontSizePx
            typeface = Typeface.DEFAULT
        }.fontMetrics
        val expectedAdjustment = (metrics.descent - metrics.ascent - fontSizePx).coerceAtLeast(0f)

        composeRule.runOnIdle { preferences.value = preferences.value.copy(lineSpacingScale = 2f) }
        val spacedLyric = lyric.fetchSemanticsNode().boundsInRoot
        val spacedTranslation = translation.fetchSemanticsNode().boundsInRoot
        assertEquals(defaultLyric.height, spacedLyric.height, 1f)
        assertEquals(defaultTranslation.height, spacedTranslation.height, 1f)
        val defaultGap = defaultTranslation.top - defaultLyric.bottom
        val spacedGap = spacedTranslation.top - spacedLyric.bottom
        assertEquals(expectedAdjustment, spacedGap - defaultGap, 1f)
    }

    @Test
    fun `wrapped preview baseline spacing follows the native font leading adjustment`() {
        val preferences = mutableStateOf(FloatingLyricsPreferences(
            fontSizeSp = 28f, showTranslation = false, sentenceCount = 1,
            longLineMode = FLOATING_LYRICS_LONG_LINE_WRAP
        ))
        composeRule.setContent {
            MaterialTheme { FloatingLyricsLines(preferences.value, Modifier.width(150.dp)) }
        }
        val resource = CoreCommonR.string.settings_floating_lyrics_preview_line
        val defaultLayout = previewTextLayout(resource)
        assertTrue(defaultLayout.lineCount > 1)
        val defaultGap = defaultLayout.getLineBaseline(1) - defaultLayout.getLineBaseline(0)
        val fontSizePx = with(defaultLayout.layoutInput.density) { defaultLayout.layoutInput.style.fontSize.toPx() }
        val metrics = Paint().apply {
            textSize = fontSizePx
            typeface = Typeface.DEFAULT_BOLD
        }.fontMetrics
        val expectedAdjustment = (metrics.descent - metrics.ascent - fontSizePx).coerceAtLeast(0f)

        composeRule.runOnIdle { preferences.value = preferences.value.copy(lineSpacingScale = 2f) }
        val spacedLayout = previewTextLayout(resource)
        val spacedGap = spacedLayout.getLineBaseline(1) - spacedLayout.getLineBaseline(0)
        assertTrue(spacedGap > defaultGap)
        assertEquals(expectedAdjustment, spacedGap - defaultGap, 2f)
        assertEquals(defaultLayout.lineCount, spacedLayout.lineCount)
    }

    @Test
    fun `height constrained wrapped preview keeps the requested line height`() {
        val height = mutableStateOf(160.dp)
        val preferences = FloatingLyricsPreferences(
            fontSizeSp = 28f, showTranslation = false, sentenceCount = 1,
            longLineMode = FLOATING_LYRICS_LONG_LINE_WRAP, lineSpacingScale = 2f
        )
        composeRule.setContent {
            MaterialTheme { FloatingLyricsLines(preferences, Modifier.width(150.dp).height(height.value)) }
        }
        val resource = CoreCommonR.string.settings_floating_lyrics_preview_line
        val fullLayout = previewTextLayout(resource)
        assertTrue(fullLayout.lineCount > 1)
        assertTrue(fullLayout.layoutInput.style.lineHeight.value > 32f)

        composeRule.runOnIdle { height.value = 38.dp }
        val constrained = previewTextLayout(resource)
        assertEquals(1, constrained.lineCount)
        assertEquals(fullLayout.layoutInput.style.lineHeight, constrained.layoutInput.style.lineHeight)
    }

    private fun previewTextLayout(resource: Int): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onAllNodesWithText(context.getString(resource), useUnmergedTree = true)
            .onFirst().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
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
