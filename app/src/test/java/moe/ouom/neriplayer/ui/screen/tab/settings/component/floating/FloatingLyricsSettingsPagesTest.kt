package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.app.Application
import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_FONT_SIZE_SP
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-w400dp-h1000dp")
class FloatingLyricsSettingsPagesTest {
    @get:Rule
    val composeRule = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `overview keeps switches and opens style and position as nested pages`() {
        val opened = mutableListOf<SettingsPage>()
        composeRule.setContent {
            CompositionLocalProvider(LocalSettingsPageNavigator provides { opened += it }) {
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        SettingsFloatingLyricsSection(
                            preferences = FloatingLyricsPreferences(),
                            onPreferencesChange = {}
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_floating_lyrics_enable)).assertExists()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_floating_lyrics_hide_on_pause)).assertExists()
        composeRule.onAllNodesWithText(text(CoreCommonR.string.settings_floating_lyrics_font_size))
            .assertCountEquals(0)
        composeRule.onAllNodesWithText(text(CoreCommonR.string.settings_floating_lyrics_position_x))
            .assertCountEquals(0)

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_floating_lyrics_style_page)).performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_floating_lyrics_position_page)).performClick()
        assertEquals(listOf(SettingsPage.FloatingLyricsStyle, SettingsPage.FloatingLyricsPosition), opened)
    }

    @Test
    fun `tap through switch only appears once long press drag is off`() {
        val preferences = mutableStateOf(FloatingLyricsPreferences())
        val saved = mutableListOf<FloatingLyricsPreferences>()
        composeRule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SettingsFloatingLyricsSection(
                        preferences = preferences.value,
                        onPreferencesChange = { saved += it }
                    )
                }
            }
        }
        val tapThrough = text(CoreCommonR.string.settings_floating_lyrics_click_through)
        composeRule.onAllNodesWithText(tapThrough).assertCountEquals(0)

        composeRule.runOnIdle { preferences.value = FloatingLyricsPreferences(longPressDragEnabled = false) }
        composeRule.onNodeWithText(tapThrough).assertExists().performClick()
        composeRule.runOnIdle { assertEquals(false, saved.last().clickThroughEnabled) }
    }

    @Test
    fun `slider drags preview the overlay and are saved once on release`() {
        val preferences = mutableStateOf(FloatingLyricsPreferences())
        val saved = mutableListOf<FloatingLyricsPreferences>()
        val overlay = mutableListOf<FloatingLyricsPreferences>()
        lateinit var editor: FloatingLyricsEditor
        composeRule.setContent {
            editor = rememberFloatingLyricsEditor(
                preferences = preferences.value,
                onPreferencesChange = { saved += it },
                onOverlayPreview = { overlay += it }
            )
        }

        composeRule.runOnIdle {
            editor.drag { it.copy(fontSizeSp = 40f) }
            editor.drag { it.copy(lyricAlpha = 0.5f) }
        }
        composeRule.runOnIdle {
            assertTrue(saved.isEmpty())
            assertEquals(MAX_FLOATING_LYRICS_FONT_SIZE_SP, overlay.last().fontSizeSp)
            assertEquals(0.5f, editor.preview.lyricAlpha)
            assertEquals(MAX_FLOATING_LYRICS_FONT_SIZE_SP, editor.preview.fontSizeSp)
            editor.commitDrag()
        }
        composeRule.runOnIdle {
            assertEquals(1, saved.size)
            assertEquals(MAX_FLOATING_LYRICS_FONT_SIZE_SP, saved.single().fontSizeSp)
            assertEquals(0.5f, saved.single().lyricAlpha)
            // 仓库还没回推时继续显示草稿，滑块不回弹
            assertEquals(0.5f, editor.preview.lyricAlpha)
            preferences.value = saved.single()
        }
        composeRule.runOnIdle {
            assertEquals(saved.single(), editor.preview)
            assertEquals(saved.single(), editor.committed)
        }
    }

    @Test
    fun `a switch flipped before the slider value is echoed back keeps that value`() {
        val saved = mutableListOf<FloatingLyricsPreferences>()
        lateinit var editor: FloatingLyricsEditor
        composeRule.setContent {
            editor = rememberFloatingLyricsEditor(
                preferences = FloatingLyricsPreferences(),
                onPreferencesChange = { saved += it },
                onOverlayPreview = {}
            )
        }
        composeRule.runOnIdle {
            editor.drag { it.copy(fontSizeSp = 30f) }
            editor.commitDrag()
            // 仓库还没回推新字号，此时关闭翻译
            editor.update { it.copy(showTranslation = false) }
        }
        composeRule.runOnIdle {
            assertEquals(false, saved.last().showTranslation)
            assertEquals(30f, saved.last().fontSizeSp)
        }
    }

    @Test
    fun `an earlier save echoed back mid drag keeps the newer slider draft`() {
        val preferences = mutableStateOf(FloatingLyricsPreferences())
        val saved = mutableListOf<FloatingLyricsPreferences>()
        lateinit var editor: FloatingLyricsEditor
        composeRule.setContent {
            editor = rememberFloatingLyricsEditor(
                preferences = preferences.value,
                onPreferencesChange = { saved += it },
                onOverlayPreview = {}
            )
        }
        composeRule.runOnIdle {
            editor.drag { it.copy(fontSizeSp = 30f) }
            editor.commitDrag()
            editor.drag { it.copy(lyricAlpha = 0.5f) }
            // 字号的保存结果此时才回推，透明度还在拖
            preferences.value = saved.single()
        }
        composeRule.runOnIdle {
            assertEquals(0.5f, editor.preview.lyricAlpha)
            editor.commitDrag()
        }
        composeRule.runOnIdle {
            assertEquals(0.5f, saved.last().lyricAlpha)
            assertEquals(30f, saved.last().fontSizeSp)
            preferences.value = saved.last()
        }
        composeRule.runOnIdle { assertEquals(saved.last(), editor.preview) }
    }

    private fun text(resource: Int): String = context.getString(resource)
}
