package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class LyricLineSpacingSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sliderShowsAndCommitsTheConfiguredSpacing() {
        assumeComposeHostAvailable()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scale = mutableFloatStateOf(1f)
        composeRule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "6750A4", uiStyle = UiStyle.Clean, animateColors = false) {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).testTag("spacing-setting")) {
                    MiuixSettingsSectionIntro(
                        title = stringResource(CoreCommonR.string.settings_lyrics_appearance_section),
                        description = stringResource(CoreCommonR.string.settings_lyrics_appearance_section_desc)
                    )
                    LyricLineSpacingSettings(scale.floatValue) { scale.floatValue = it }
                }
            }
        }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_lyrics_line_spacing)).assertIsDisplayed()
        val slider = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        for (value in listOf(0.5f, 1f, 1.3f, 2f)) {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { action -> assertTrue(action(value)) }
            composeRule.runOnIdle { assertEquals(value, scale.floatValue, 0.001f) }
            val percent = (value * 100).roundToInt()
            composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_lyrics_font_scale_value, percent))
                .assertIsDisplayed()
            val prefix = InstrumentationRegistry.getArguments().getString("capturePrefix")
                ?.replace(Regex("[^a-zA-Z0-9_-]"), "-")?.take(60)?.takeIf(String::isNotBlank)
            if (prefix != null) {
                val image = composeRule.onNodeWithTag("spacing-setting").captureToImage().asAndroidBitmap()
                val file = File(checkNotNull(context.getExternalFilesDir(null)), "$prefix-setting-$percent.png")
                file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
        }
    }
}
