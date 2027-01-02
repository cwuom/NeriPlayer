package moe.ouom.neriplayer.ui.theme

import android.content.Context
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineBreak
import moe.ouom.neriplayer.ui.settings.settingGlyphFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock

class AppCustomFontTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `withFontFamily leaves typography untouched when fontFamily is null`() {
        assertSame(NeriTypography, NeriTypography.withFontFamily(null))
        assertSame(CleanTypography, CleanTypography.withFontFamily(null))
    }

    @Test
    fun `withFontFamily applies fontFamily to all 15 material typography slots and preserves phrase breaking`() {
        val custom = FontFamily.Serif
        val updated = CleanTypography.withFontFamily(custom).breakingAtPhrases()
        val allStyles = listOf(
            updated.displayLarge,
            updated.displayMedium,
            updated.displaySmall,
            updated.headlineLarge,
            updated.headlineMedium,
            updated.headlineSmall,
            updated.titleLarge,
            updated.titleMedium,
            updated.titleSmall,
            updated.bodyLarge,
            updated.bodyMedium,
            updated.bodySmall,
            updated.labelLarge,
            updated.labelMedium,
            updated.labelSmall
        )

        assertTrue(allStyles.all { it.fontFamily == custom })
        assertTrue(allStyles.all { it.lineBreak.wordBreak == LineBreak.WordBreak.Phrase })
        assertEquals(CleanTypography.titleLarge.fontWeight, updated.titleLarge.fontWeight)
        assertEquals(CleanTypography.bodyLarge.fontSize, updated.bodyLarge.fontSize)
    }

    @Test
    fun `loader returns default state for blank missing or unmanaged paths`() {
        AppFontLoader.clearCache()
        val context = mock(Context::class.java).also {
            doReturn(temporaryFolder.root).`when`(it).filesDir
        }
        val outsideFile = temporaryFolder.newFile("outside.ttf")

        assertEquals(AppCustomFontState(), AppFontLoader.peekCached(null))
        assertEquals(AppCustomFontState(), AppFontLoader.peekCached("  "))
        assertNull(AppFontLoader.peekCached("/missing/font.ttf"))
        assertEquals(AppCustomFontState(), AppFontLoader.load(context, null))
        assertEquals(AppCustomFontState(), AppFontLoader.load(context, outsideFile.absolutePath))
        assertEquals(AppCustomFontState(), AppFontLoader.load(context, "${temporaryFolder.root.absolutePath}/custom_font/missing.ttf"))
    }

    @Test
    fun `custom font setting key has a registered setting glyph`() {
        assertNotNull(settingGlyphFor("custom_font_path"))
    }
}
