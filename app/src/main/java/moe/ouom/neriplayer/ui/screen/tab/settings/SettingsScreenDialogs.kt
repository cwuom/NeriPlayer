package moe.ouom.neriplayer.ui.screen.tab.settings

import androidx.compose.runtime.Composable
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsAccountAuthDialogs
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.SettingsDialogState
import moe.ouom.neriplayer.ui.screen.tab.settings.dialog.SettingsGitHubDialogs
import moe.ouom.neriplayer.ui.screen.tab.settings.dialog.SettingsPreferenceDialogs
import moe.ouom.neriplayer.ui.screen.tab.settings.dialog.SettingsWebDavDialogs
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.DownloadDirectoryDialogs
import moe.ouom.neriplayer.ui.screen.tab.settings.home.SettingsHomeStartPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.listentogether.SettingsListenTogetherDialogs
import moe.ouom.neriplayer.ui.screen.tab.settings.page.cards
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostBindings

@Composable
internal fun SettingsScreenDialogs(bindings: AppSettingsHostBindings, pages: SettingsDetailPages) {
    val dialogs = pages.cards.dialogs
    SettingsAccountAuthDialogs(pages.accounts, pages.message.dialog) { pages.message.dialog = it }
    PreferenceDialogs(bindings, dialogs, pages.cards.homeStart)
    SettingsListenTogetherDialogs(pages.listenTogether)
    SettingsGitHubDialogs(
        showGitHubConfigDialog = dialogs.gitHubConfig,
        onShowGitHubConfigDialogChange = { dialogs.gitHubConfig = it },
        showClearGitHubConfigDialog = dialogs.clearGitHubConfig,
        onShowClearGitHubConfigDialogChange = { dialogs.clearGitHubConfig = it }
    )
    SettingsWebDavDialogs(
        showWebDavConfigDialog = dialogs.webDavConfig,
        onShowWebDavConfigDialogChange = { dialogs.webDavConfig = it },
        showClearWebDavConfigDialog = dialogs.clearWebDavConfig,
        onShowClearWebDavConfigDialogChange = { dialogs.clearWebDavConfig = it }
    )
    DownloadDirectoryDialogs(controller = pages.downloadDirectory)
}

@Composable
private fun PreferenceDialogs(
    bindings: AppSettingsHostBindings,
    dialogs: SettingsDialogState,
    homeStart: SettingsHomeStartPresentation
) {
    val appearance = bindings.state.appearance
    val actions = bindings.appearanceActions
    SettingsPreferenceDialogs(
        showDefaultStartDestinationDialog = dialogs.startDestination,
        onShowDefaultStartDestinationDialogChange = { dialogs.startDestination = it },
        homeStartAvailable = homeStart.available,
        exploreStartAvailable = homeStart.exploreAvailable,
        effectiveDefaultStartDestination = homeStart.destination,
        onDefaultStartDestinationChange = bindings.homeActions.onDefaultStartDestinationChange,
        showColorPickerDialog = dialogs.colorPicker,
        onShowColorPickerDialogChange = { dialogs.colorPicker = it },
        seedColorHex = appearance.theme.themeSeedColor,
        themeColorPalette = appearance.theme.themeColorPalette,
        onSeedColorChange = actions.onSeedColorChange,
        onAddColorToPalette = actions.onAddColorToPalette,
        onRemoveColorFromPalette = actions.onRemoveColorFromPalette,
        showDpiDialog = dialogs.uiScale,
        onShowDpiDialogChange = { dialogs.uiScale = it },
        uiDensityScale = appearance.visualBackground.uiDensityScale,
        onUiDensityScaleChange = actions.onUiDensityScaleChange
    )
}
