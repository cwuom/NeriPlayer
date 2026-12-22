package moe.ouom.neriplayer.ui.screen.tab.settings

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.settings.appearance.ThemeMode
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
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
import org.junit.rules.ExternalResource

/**
 * The app container with a database of its own. It may still hold the application of an earlier test,
 * which cannot open the real file.
 */
class SettingsAppRule : ExternalResource() {
    private var previous: NeriUserDataDatabase? = null
    private var own: NeriUserDataDatabase? = null
    private var earlierSaves = emptySet<Job>()

    override fun before() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val database = Room.inMemoryDatabaseBuilder(application, NeriUserDataDatabase::class.java).build()
        own = database
        previous = NeriUserDataDatabase.replaceForTest(database)
        earlierSaves = ManagedDownloadStorage.snapshotJobsForTest()
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }

    override fun after() {
        dropDelayedSaves()
        NeriUserDataDatabase.replaceForTest(previous)
        own?.close()
    }

    /** The settings look at the download folder and save what they found a second later, into whatever database is there. */
    private fun dropDelayedSaves() = runBlocking {
        val saves = ManagedDownloadStorage.snapshotJobsForTest() - earlierSaves
        ManagedDownloadStorage.invalidateSnapshotForTest()
        withTimeout(SAVE_TIMEOUT_MS) { saves.forEach { it.cancelAndJoin() } }
    }

    private companion object {
        const val SAVE_TIMEOUT_MS = 5_000L
    }
}

/** Everything the settings screen needs from the app around it; use it together with [SettingsAppRule]. */
@Composable
internal fun rememberTestSettingsBindings(
    environment: AppSettingsHostEnvironment = testSettingsEnvironment()
): AppSettingsHostBindings {
    val application = ApplicationProvider.getApplicationContext<Application>()
    val repository = remember { SettingsRepository(application) }
    val scope = rememberCoroutineScope()
    val offset = rememberUpdatedState(0L)
    return AppSettingsHostBindings(
        repository = repository,
        listenTogether = AppSettingsListenTogetherDependencies(
            AppContainer.listenTogetherPreferences,
            AppContainer.listenTogetherApi,
            AppContainer.listenTogetherSessionManager
        ),
        state = rememberAppSettingsRouteState(repository, ThemePreferenceSnapshot(), PlaybackPreferenceSnapshot()),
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
        environment = environment
    )
}

internal fun testSettingsEnvironment(
    requestedPage: SettingsPage? = null,
    onPageRequestConsumed: () -> Unit = {},
    onReturnFromShortcut: () -> Unit = {},
    settingsVisible: () -> Boolean = { true }
) = AppSettingsHostEnvironment(
    isDarkTheme = false,
    themeMode = ThemeMode.LIGHT,
    onThemeToggleRequest = { _, _ -> },
    onThemeModeRequest = { _, _, _ -> },
    backgroundImageAlpha = 1f,
    defaultStartDestination = Destinations.Home.route,
    homeHasRecentUsage = true,
    onBeforeLanguageRestart = {},
    onLanguageChanged = {},
    coherentFeedbackEnabled = false,
    requestedPage = requestedPage,
    onPageRequestConsumed = onPageRequestConsumed,
    onReturnFromShortcut = onReturnFromShortcut,
    settingsVisible = settingsVisible
)
