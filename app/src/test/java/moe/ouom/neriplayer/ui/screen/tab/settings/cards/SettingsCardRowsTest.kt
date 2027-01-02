package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ui.component.playback.NowPlayingSongTitle
import moe.ouom.neriplayer.ui.component.song.FavoriteHeartLook
import moe.ouom.neriplayer.ui.component.song.LocalFavoriteHeartLook
import moe.ouom.neriplayer.ui.component.song.LocalShowSongSubtitles
import moe.ouom.neriplayer.ui.component.song.SongTitle
import moe.ouom.neriplayer.ui.rememberNeriAppPreferences
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsDetailPages
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.rememberSettingsNavigationState
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.cards
import moe.ouom.neriplayer.ui.screen.tab.settings.rememberSettingsDetailPages
import moe.ouom.neriplayer.ui.screen.tab.settings.rememberTestSettingsBindings
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Draws the real pages and looks for every setting a card claims to hold. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h6000dp")
class SettingsCardRowsTest {
    @get:Rule(order = 0)
    val app = SettingsAppRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var page by mutableStateOf(SettingsPage.General)

    @Test
    fun songSubtitleSwitchUpdatesListAndPlayerWithoutChangingTheSong() {
        val repository = SettingsRepository(application)
        composeRule.setContent {
            val prefs = rememberNeriAppPreferences(
                repository, application, ThemePreferenceSnapshot(), PlaybackPreferenceSnapshot()
            )
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", animateColors = false
            ) {
                val pages = rememberPages()
                Column {
                    CompositionLocalProvider(LocalShowSongSubtitles provides prefs.showSongSubtitles) {
                        SongTitle("Track", null, TextStyle.Default, subtitle = "别名")
                        NowPlayingSongTitle("Song", true, TextStyle.Default, subtitle = "译名")
                    }
                    LazyColumn { settingsCards(SettingsPage.Personalization, pages.cards) }
                }
            }
        }
        fun checkTitles(listTitle: String, playerTitle: String) {
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText(listTitle)).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(playerTitle).assertIsDisplayed()
        }
        val toggle = composeRule.onNodeWithText(application.getString(CoreCommonR.string.settings_show_song_subtitles))
        checkTitles("Track（别名）", "Song（译名）")
        toggle.assertIsDisplayed().performClick()
        checkTitles("Track", "Song")
        toggle.performClick()
        checkTitles("Track（别名）", "Song（译名）")
    }

    @Test
    fun heartCardOpensInTheStateTheAppAlreadyReadAndSavesTheSwitch() {
        val repository = SettingsRepository(application)
        var look by mutableStateOf(FavoriteHeartLook(enabled = false))
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", animateColors = false
            ) {
                val pages = rememberPages()
                CompositionLocalProvider(LocalFavoriteHeartLook provides look) {
                    LazyColumn { settingsCards(SettingsPage.Personalization, pages.cards) }
                }
            }
        }
        val shape = application.getString(CoreCommonR.string.settings_favorite_heart_shape_title)
        composeRule.onNodeWithText(shape).assertDoesNotExist()

        composeRule.runOnIdle { look = FavoriteHeartLook() }
        composeRule.onNodeWithText(shape).assertIsDisplayed()

        composeRule.onNodeWithText(application.getString(CoreCommonR.string.settings_favorite_heart_title)).performClick()
        composeRule.waitUntil(5_000) { !runBlocking { repository.favoriteHeartEnabledFlow.first() } }
    }

    @Test
    fun everySettingIsDrawnOnThePageItsCardBelongsTo() {
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", animateColors = false
            ) {
                val pages = rememberPages()
                LazyColumn(Modifier.fillMaxSize()) { settingsCards(page, pages.cards) }
            }
        }

        val missing = SettingsCardContents.keys.map(SettingsCard::page).distinct().flatMap { shown ->
            composeRule.runOnIdle { page = shown }
            composeRule.waitForIdle()
            shown.cards.flatMap(::rowTitles).filterNot { (_, title) ->
                composeRule.onAllNodes(hasText(title), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }.map { (key, title) -> "$shown: $key ($title)" }
        }

        assertEquals(emptyList<String>(), missing)
    }

    private fun rowTitles(card: SettingsCard): List<Pair<String, String>> {
        val keys = card.targets.filter { it.startsWith("setting:") }.map { it.removePrefix("setting:") }
        return AutoSettingsMetadata.settings
            .filter { it.keyName in keys && it.keyName !in ShownOnlyWhenRelevant }
            .filter { it.ui != SettingUiType.None && it.titleRes != 0 }
            .map { it.keyName to application.getString(it.titleRes) }
    }

    @Composable
    private fun rememberPages(): SettingsDetailPages {
        val navigation = rememberSettingsNavigationState(
            listState = rememberLazyListState(),
            dynamicColor = false,
            mobileDataFollowDefaultAudioQuality = false,
            backgroundImageUri = null,
            internationalEnabled = false
        )
        val bindings = rememberTestSettingsBindings()
        return rememberSettingsDetailPages(bindings, navigation, isActive = false, onOpenDownloadManager = {})
    }

    private companion object {
        val ShownOnlyWhenRelevant = setOf(
            // Follow the default quality until the user picks one for mobile data.
            "mobile_data_netease_audio_quality", "mobile_data_youtube_audio_quality", "mobile_data_bili_audio_quality",
            // Behind the Bilibili subtitles group, which starts folded.
            "bili_cc_subtitle_lyrics_enabled", "bili_cc_subtitle_language", "bili_cc_subtitle_ai_only_enabled",
            // Need a background picture first.
            "background_image_blur", "background_image_alpha",
            // Only on the devices that have the feature.
            "status_bar_lyrics_enabled", "hide_tablet_navigation_bar", "spatial_audio_enabled", "spatial_app_render_enabled",
            // Drawn by their own rows under another title.
            "usb_exclusive_playback", "floating_lyrics_enabled"
        )
    }
}
