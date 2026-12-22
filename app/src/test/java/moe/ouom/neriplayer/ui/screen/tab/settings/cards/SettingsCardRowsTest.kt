package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.settings.appearance.ThemeMode
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsDetailPages
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.rememberSettingsNavigationState
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.cards
import moe.ouom.neriplayer.ui.screen.tab.settings.rememberSettingsDetailPages
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostBindings
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostEnvironment
import moe.ouom.neriplayer.ui.settings.route.AppSettingsListenTogetherDependencies
import moe.ouom.neriplayer.ui.settings.route.rememberAppAppearanceSettingsActions
import moe.ouom.neriplayer.ui.settings.route.rememberAppAudioQualitySettingsActions
import moe.ouom.neriplayer.ui.settings.route.rememberAppHomeSettingsActions
import moe.ouom.neriplayer.ui.settings.route.rememberAppLyricOffsetSettingsOwner
import moe.ouom.neriplayer.ui.settings.route.rememberAppLyricSettingsActions
import moe.ouom.neriplayer.ui.settings.route.rememberAppPlaybackSettingsActions
import moe.ouom.neriplayer.ui.settings.route.rememberAppSettingsCacheClearOwner
import moe.ouom.neriplayer.ui.settings.route.rememberAppSettingsRouteState
import moe.ouom.neriplayer.ui.settings.route.rememberAppStorageSettingsActions
import moe.ouom.neriplayer.ui.settings.route.rememberAppUsbExclusiveSettingsActions
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Draws the real pages and looks for every setting a card claims to hold. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h6000dp")
class SettingsCardRowsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var page by mutableStateOf(SettingsPage.General)
    private var previousDatabase: NeriUserDataDatabase? = null
    private var ownDatabase: NeriUserDataDatabase? = null

    /** The app container may still hold the application of an earlier test, which cannot open the real file. */
    @Before
    fun useOwnDatabase() {
        val database = Room.inMemoryDatabaseBuilder(application, NeriUserDataDatabase::class.java).build()
        ownDatabase = database
        previousDatabase = NeriUserDataDatabase.replaceForTest(database)
    }

    @After
    fun restoreDatabase() {
        NeriUserDataDatabase.replaceForTest(previousDatabase)
        ownDatabase?.close()
    }

    @Test
    fun everySettingIsDrawnOnThePageItsCardBelongsTo() {
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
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
        val repository = remember { SettingsRepository(application) }
        val scope = rememberCoroutineScope()
        val state = rememberAppSettingsRouteState(repository, ThemePreferenceSnapshot(), PlaybackPreferenceSnapshot())
        val offset = rememberUpdatedState(0L)
        val bindings = AppSettingsHostBindings(
            repository = repository,
            listenTogether = AppSettingsListenTogetherDependencies(
                AppContainer.listenTogetherPreferences,
                AppContainer.listenTogetherApi,
                AppContainer.listenTogetherSessionManager
            ),
            state = state,
            appearanceActions = rememberAppAppearanceSettingsActions(repository, scope) {},
            lyricsActions = rememberAppLyricSettingsActions(
                repository, scope, rememberAppLyricOffsetSettingsOwner(repository), offset, offset
            ),
            qualityActions = rememberAppAudioQualitySettingsActions(repository, scope),
            playbackActions = rememberAppPlaybackSettingsActions(repository, scope),
            usbActions = rememberAppUsbExclusiveSettingsActions(repository, scope),
            homeActions = rememberAppHomeSettingsActions(repository, scope),
            storageActions = rememberAppStorageSettingsActions(
                repository, scope, rememberAppSettingsCacheClearOwner(application), remember { SnackbarHostState() }
            ),
            environment = AppSettingsHostEnvironment(
                isDarkTheme = false,
                themeMode = ThemeMode.LIGHT,
                onThemeToggleRequest = { _, _ -> },
                onThemeModeRequest = { _, _, _ -> },
                backgroundImageAlpha = 1f,
                defaultStartDestination = Destinations.Home.route,
                homeHasRecentUsage = true,
                onBeforeLanguageRestart = {},
                onLanguageChanged = {},
                coherentFeedbackEnabled = false
            )
        )
        val navigation = rememberSettingsNavigationState(
            listState = rememberLazyListState(),
            dynamicColor = false,
            mobileDataFollowDefaultAudioQuality = false,
            backgroundImageUri = null,
            internationalEnabled = false
        )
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
            "status_bar_lyrics_enabled", "hide_tablet_navigation_bar",
            // Drawn by their own rows under another title.
            "usb_exclusive_playback", "floating_lyrics_enabled"
        )
    }
}
