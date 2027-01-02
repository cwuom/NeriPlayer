package moe.ouom.neriplayer.ui.screen.tab.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.activity.LocalizedAppContent
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.settings.appearance.ThemeMode
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.destination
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
        // First: a container that starts with the other database in place keeps using it after it was closed.
        startTestContainer(application)
        val database = Room.inMemoryDatabaseBuilder(application, NeriUserDataDatabase::class.java).build()
        own = database
        previous = NeriUserDataDatabase.replaceForTest(database)
        earlierSaves = ManagedDownloadStorage.snapshotJobsForTest()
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

/** Pages that were merged into another one would only show that one again. */
internal val settingsPagesToTest = SettingsPage.entries.map { it.destination }.distinct()

/** One settings page (the start page without [page]) the way the app shows it. */
@Composable
internal fun ComponentActivity.TestSettingsPage(
    page: SettingsPage?,
    language: LanguageManager.Language,
    uiStyle: UiStyle = UiStyle.Material,
    dark: Boolean = false
) {
    // 换语言会换掉 Context，和 MainActivity 一样先把宿主固定下来
    CompositionLocalProvider(LocalActivity provides this, LocalActivityResultRegistryOwner provides this) {
        LocalizedAppContent(language) {
            NeriTheme(
                followSystemDark = false,
                forceDark = dark,
                dynamicColor = false,
                seedColorHex = "885522",
                uiStyle = uiStyle,
                animateColors = false
            ) {
                // 背景和默认文字颜色在应用里由外层给出
                Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onSurface) {
                    key(page, uiStyle) {
                        SettingsScreen(
                            listState = rememberLazyListState(),
                            bindings = rememberTestSettingsBindings(testSettingsEnvironment(requestedPage = page, dark = dark)),
                            isActive = true,
                            onNavigateToDownloadManager = {},
                            reselectRequests = null
                        )
                    }
                }
            }
        }
    }
}

internal fun testSettingsEnvironment(
    requestedPage: SettingsPage? = null,
    onPageRequestConsumed: () -> Unit = {},
    onReturnFromShortcut: () -> Unit = {},
    settingsVisible: () -> Boolean = { true },
    dark: Boolean = false,
    onThemeToggleRequest: (Offset, Float) -> Unit = { _, _ -> }
) = AppSettingsHostEnvironment(
    isDarkTheme = dark,
    themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
    onThemeToggleRequest = onThemeToggleRequest,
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
