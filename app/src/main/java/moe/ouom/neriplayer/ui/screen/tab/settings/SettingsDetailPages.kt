package moe.ouom.neriplayer.ui.screen.tab.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.settings.background.BackgroundImageStorage
import moe.ouom.neriplayer.data.settings.font.AppFontStorage
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.ModsPageState
import moe.ouom.neriplayer.ui.screen.mod.modPageItems
import moe.ouom.neriplayer.ui.screen.mod.rememberModsPageState
import moe.ouom.neriplayer.ui.screen.server.MusicServerSettingsContent
import moe.ouom.neriplayer.ui.screen.tab.settings.about.settingsAboutPageItems
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.BackgroundImagePickerPort
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.CustomFontPickerPort
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.rememberSettingsBackgroundImageDraft
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.rememberSettingsBackgroundImagePicker
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.rememberSettingsCustomFontPicker
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsSettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsAccountAuthController
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsLoginExpandedContent
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.accountProfilesActiveState
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.rememberSettingsAccountAuthController
import moe.ouom.neriplayer.ui.screen.tab.settings.backup.ObserveSettingsBackupPlaylistCount
import moe.ouom.neriplayer.ui.screen.tab.settings.backup.SettingsBackupRemoteDialogPort
import moe.ouom.neriplayer.ui.screen.tab.settings.backup.SettingsBackupTransferController
import moe.ouom.neriplayer.ui.screen.tab.settings.backup.rememberSettingsBackupTransferController
import moe.ouom.neriplayer.ui.screen.tab.settings.backup.settingsBackupPageItems
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.SettingsBackgroundImageControls
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.SettingsCardContext
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.SettingsCustomFontControls
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.SettingsDialogState
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.UsbExclusivePlaybackSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.rememberSettingsDialogState
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.settingsCards
import moe.ouom.neriplayer.ui.screen.tab.settings.component.XiaomiSuperIslandSettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.component.floating.floatingLyricsDetailPageItems
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.DownloadDirectorySettingsController
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.rememberDownloadDirectorySettingsController
import moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat.HeartbeatDislikePageState
import moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat.heartbeatDetailPageItems
import moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat.rememberHeartbeatDislikePageState
import moe.ouom.neriplayer.ui.screen.tab.settings.home.SettingsHomeStartPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.home.rememberSettingsHomeStartPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.listentogether.SettingsListenTogetherController
import moe.ouom.neriplayer.ui.screen.tab.settings.listentogether.SettingsListenTogetherSection
import moe.ouom.neriplayer.ui.screen.tab.settings.listentogether.rememberSettingsListenTogetherController
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.SettingsNavigationState
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.cards
import moe.ouom.neriplayer.ui.screen.tab.settings.page.miuixSettingsSectionCardItem
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.rememberSettingsStorageControls
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.settingsStorageCacheDetailsItem
import moe.ouom.neriplayer.ui.screen.tab.settings.update.settingsAppUpdatePageItems
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostBindings
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** The controllers behind the detail pages. They outlive any single page, so leaving one keeps its work going. */
@Stable
internal class SettingsDetailPages(
    val cards: SettingsCardContext,
    val navigation: SettingsNavigationState,
    val accounts: SettingsAccountAuthController,
    val accountProfilesActive: Boolean,
    val backup: SettingsBackupTransferController,
    val downloadDirectory: DownloadDirectorySettingsController,
    val listenTogether: SettingsListenTogetherController,
    val heartbeat: HeartbeatDislikePageState,
    val mods: ModsPageState,
    val message: SettingsMessages
)

/** Feedback of the account, folder and about actions: a snackbar, or a dialog that waits for the user. */
@Stable
internal class SettingsMessages(val show: (String) -> Unit) {
    var dialog by mutableStateOf<UiText?>(null)

    fun showDialog(message: String?) {
        dialog = message?.let(UiText::Literal)
    }
}

@Composable
internal fun rememberSettingsDetailPages(
    bindings: AppSettingsHostBindings,
    navigation: SettingsNavigationState,
    isActive: Boolean,
    onOpenDownloadManager: () -> Unit
): SettingsDetailPages {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val message = remember(context) { SettingsMessages { AppFeedback.show(context = context, message = it) } }
    val downloadDirectory = rememberDownloadDirectorySettingsController(
        downloadDirectoryUri = bindings.state.other.storage.downloadDirectoryUri,
        saveDownloadDirectory = bindings.storageActions.saveDownloadDirectory,
        onInlineMessageChange = message::showDialog,
        onShowMessage = message.show
    )
    val storage = rememberSettingsStorageControls(bindings.storageActions) {
        navigation.activePage = SettingsPage.StorageCacheDetails
    }
    val backup = rememberSettingsBackupTransferController(bindings.environment.onBeforeLanguageRestart)
    val activePage = navigation.activePage
    val accountProfilesActive by accountProfilesActiveState(isActive, bindings.environment.settingsVisible, activePage)
    LaunchedEffect(activePage) { storage.usage.requestIfDetailsPage(activePage) }
    ObserveSettingsBackupPlaylistCount(activePage, context, backup)
    return SettingsDetailPages(
        cards = SettingsCardContext(
            bindings = bindings,
            preferences = remember(context) { AutoSettingsRepository(context) },
            scope = scope,
            dialogs = rememberSettingsDialogState(),
            homeStart = rememberHomeStart(bindings),
            background = rememberBackgroundImageControls(bindings, scope),
            customFont = rememberCustomFontControls(bindings, scope, message.show),
            downloadDirectory = downloadDirectory,
            storage = storage,
            onOpenDownloadManager = onOpenDownloadManager
        ),
        navigation = navigation,
        accounts = rememberSettingsAccountAuthController { message.dialog = it },
        accountProfilesActive = accountProfilesActive,
        backup = backup,
        downloadDirectory = downloadDirectory,
        listenTogether = rememberSettingsListenTogetherController(
            preferences = bindings.listenTogether.preferences,
            api = bindings.listenTogether.api,
            sessionManager = bindings.listenTogether.sessionManager,
            onMessage = { AppFeedback.showToast(context = context, message = it) }
        ),
        heartbeat = rememberHeartbeatDislikePageState(activePage),
        mods = rememberModsPageState(activePage),
        message = message
    )
}

@Composable
private fun rememberHomeStart(bindings: AppSettingsHostBindings): SettingsHomeStartPresentation =
    rememberSettingsHomeStartPresentation(
        resources = LocalResources.current,
        configuredDestination = bindings.environment.defaultStartDestination,
        cards = bindings.state.other.homeCards,
        international = bindings.state.other.internationalizationEnabled,
        hasRecentUsage = bindings.environment.homeHasRecentUsage
    )

@Composable
private fun rememberBackgroundImageControls(
    bindings: AppSettingsHostBindings,
    scope: CoroutineScope
): SettingsBackgroundImageControls {
    val context = LocalContext.current
    val background = bindings.state.appearance.visualBackground
    val onImageChange = bindings.appearanceActions.onBackgroundImageChange
    return SettingsBackgroundImageControls(
        draft = rememberSettingsBackgroundImageDraft(
            imageUri = background.backgroundImageUri,
            committedBlur = background.backgroundImageBlur,
            committedAlpha = bindings.environment.backgroundImageAlpha
        ),
        onPick = rememberSettingsBackgroundImagePicker(
            BackgroundImagePickerPort(background.backgroundImageUri, onImageChange)
        ),
        onClear = {
            scope.launch {
                BackgroundImageStorage.deleteManagedBackground(context, background.backgroundImageUri)
                onImageChange(null)
            }
        }
    )
}

@Composable
private fun rememberCustomFontControls(
    bindings: AppSettingsHostBindings,
    scope: CoroutineScope,
    onShowMessage: (String) -> Unit
): SettingsCustomFontControls {
    val context = LocalContext.current
    val resources = LocalResources.current
    val visual = bindings.state.appearance.visualBackground
    val onCustomFontChange = bindings.appearanceActions.onCustomFontChange
    return SettingsCustomFontControls(
        onPick = rememberSettingsCustomFontPicker(
            CustomFontPickerPort(
                previousPath = visual.customFontPath,
                onCustomFontChange = onCustomFontChange,
                onShowMessage = onShowMessage
            )
        ),
        onClear = {
            scope.launch {
                AppFontStorage.deleteManagedFont(context, visual.customFontPath)
                onCustomFontChange(null, null)
                onShowMessage(resources.getString(moe.ouom.neriplayer.common.R.string.settings_custom_font_reset_done))
            }
        }
    )
}

/** Pages that lay themselves out come from [ownLayoutPages]; every other page is its list of cards. */
internal fun LazyListScope.settingsDetailPageItems(page: SettingsPage, pages: SettingsDetailPages) {
    val ownLayout = ownLayoutPages(pages)[page]
    if (ownLayout == null) settingsCards(page, pages.cards) else ownLayout()
}

private fun ownLayoutPages(pages: SettingsDetailPages): Map<SettingsPage, LazyListScope.() -> Unit> {
    val bindings = pages.cards.bindings
    return floatingLyricsDetailPageItems(bindings.state.lyrics, bindings.lyricsActions) +
        heartbeatDetailPageItems(pages.heartbeat) +
        modPageItems(pages.mods) +
        accountAndSyncPages(pages) +
        devicePages(pages) +
        appPages(pages)
}

private fun accountAndSyncPages(pages: SettingsDetailPages) = mapOf<SettingsPage, LazyListScope.() -> Unit>(
    SettingsPage.Accounts to {
        item(key = "accounts") {
            SettingsLoginExpandedContent(
                controller = pages.accounts,
                onOpenMusicServers = { pages.navigation.activePage = SettingsPage.MusicServers },
                isActive = pages.accountProfilesActive
            )
        }
    },
    SettingsPage.MusicServers to { item(key = "music_servers") { MusicServerSettingsContent() } },
    SettingsPage.Backup to {
        settingsBackupPageItems(
            controller = pages.backup,
            repository = pages.cards.preferences,
            scope = pages.cards.scope,
            remoteDialogs = backupRemoteDialogs(pages.cards.dialogs)
        )
    },
    SettingsPage.ListenTogether to {
        miuixSettingsSectionCardItem(key = "listen_together") {
            SettingsListenTogetherSection(controller = pages.listenTogether, modifier = Modifier.fillMaxWidth())
        }
    }
)

private fun backupRemoteDialogs(dialogs: SettingsDialogState) = SettingsBackupRemoteDialogPort(
    showGitHubConfigDialog = dialogs.gitHubConfig,
    showWebDavConfigDialog = dialogs.webDavConfig,
    onOpenGitHubConfig = { dialogs.gitHubConfig = true },
    onOpenClearGitHubConfig = { dialogs.clearGitHubConfig = true },
    onOpenWebDavConfig = { dialogs.webDavConfig = true },
    onOpenClearWebDavConfig = { dialogs.clearWebDavConfig = true }
)

private fun devicePages(pages: SettingsDetailPages) = mapOf<SettingsPage, LazyListScope.() -> Unit>(
    SettingsPage.AudioEffects to {
        item(key = "audio_effects") {
            AudioEffectsSettingsPage(
                usbExclusive = pages.cards.bindings.state.playback.playbackOutput.usbExclusivePlayback,
                modifier = Modifier.animateItem()
            )
        }
    },
    SettingsPage.UsbExclusive to {
        item(key = "usb_exclusive") {
            UsbExclusivePlaybackSettings(pages.cards, Modifier.animateItem())
        }
        settingsCards(SettingsPage.UsbExclusive, pages.cards)
    },
    SettingsPage.XiaomiSuperIsland to {
        item(key = "xiaomi_super_island") {
            XiaomiSuperIslandSettingsPage(
                autoSettingsRepository = pages.cards.preferences,
                settingsRepository = pages.cards.bindings.repository,
                modifier = Modifier.animateItem()
            )
        }
    }
)

private fun appPages(pages: SettingsDetailPages) = mapOf<SettingsPage, LazyListScope.() -> Unit>(
    SettingsPage.StorageCacheDetails to {
        val storage = pages.cards.storage
        settingsStorageCacheDetailsItem(
            storageDetails = storage.usage.details,
            isScanning = storage.usage.isWaitingForScan,
            scanFailed = storage.usage.scanFailed,
            onRefresh = storage.usage::requestRefresh,
            onClearCache = {
                pages.navigation.activePage = SettingsPage.Storage
                storage.cleanupVisible = true
            },
            onOpenSystemSettingsFailed = pages.message.show
        )
    },
    SettingsPage.AppUpdate to { settingsAppUpdatePageItems() },
    SettingsPage.About to {
        settingsAboutPageItems(
            devModeEnabled = pages.cards.bindings.state.appearance.theme.devModeEnabled,
            onDevModeChange = pages.cards.bindings.appearanceActions.onDevModeChange,
            onInlineMessageChange = pages.message::showDialog,
            onShowMessage = pages.message.show
        )
    }
)
