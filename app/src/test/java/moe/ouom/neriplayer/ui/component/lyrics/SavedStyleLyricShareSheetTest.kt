package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h900dp-mdpi")
class SavedStyleLyricShareSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val settings = SettingsRepository(context)
    private val label = context.getString(CoreCommonR.string.lyric_share_with_translation)
    private val song = SongItem(
        id = 42L, name = "Song", artist = "Artist", album = "Album", albumId = 0L, durationMs = 5_000L, coverUrl = null
    )
    private var open by mutableStateOf(true)

    @After
    fun restoreStyle() = runBlocking { settings.setLyricCardStyle(LyricCardStyle()) }

    @Test
    fun `leaving out translations is remembered the next time lyrics are shared`() {
        val line = LyricEntry(text = "First line", startTimeMs = 0L, endTimeMs = 1_000L)
        composeRule.setContent {
            if (open) SavedStyleLyricShareSheet(
                song = song,
                lyrics = listOf(line),
                translatedLyrics = listOf(line.copy(text = "第一句")),
                initialLine = line,
                queue = emptyList(),
                onDismiss = {},
                onShowMessage = {},
                settings = settings
            )
        }
        awaitSwitch()
        switch().assertIsSelected().performClick()
        open = false
        composeRule.waitUntil(10_000L) {
            ShadowLooper.idleMainLooper()
            runBlocking { !settings.lyricCardStyleFlow.first().showTranslation }
        }

        open = true
        awaitSwitch()
        switch().assertIsNotSelected()
        assertEquals(LyricCardStyle(showTranslation = false), runBlocking { settings.lyricCardStyleFlow.first() })
    }

    private fun switch() = composeRule.onNodeWithText(label)

    private fun awaitSwitch() = composeRule.waitUntil(10_000L) {
        ShadowLooper.idleMainLooper()
        composeRule.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()
    }
}
