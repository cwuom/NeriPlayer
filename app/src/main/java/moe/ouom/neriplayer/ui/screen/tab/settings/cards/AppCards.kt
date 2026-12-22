package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.component.LanguageSettingItem
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationExploreCard
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationHomeCard
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationLibraryCard
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.component.download.SettingsDownloadQualityContent
import moe.ouom.neriplayer.ui.screen.tab.settings.component.download.SettingsDownloadTasksContent
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.DownloadDirectorySettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.DownloadFileNameSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.StorageCacheLimitSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.StorageCleanupSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.traffic.SettingsTrafficManagementSection
import moe.ouom.neriplayer.ui.screen.tab.settings.content.YouTubeContentSettingsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.content.YouTubeLocaleSettingsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.network.ListeningMcpSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.network.NetworkSettingsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.settings.AutoSettingsSwitchItems

internal val HomeCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.HomeStart to { StartCard(it) },
    SettingsCard.HomeSections to { context ->
        SettingsPersonalizationHomeCard(
            internationalEnabled = context.bindings.state.other.internationalizationEnabled,
            homeStartAvailable = context.homeStart.available,
            state = context.bindings.state.other.homeCards,
            actions = context.bindings.homeActions
        )
    },
    SettingsCard.HomeLibrary to { context ->
        SettingsPersonalizationLibraryCard(
            settingsRepository = context.bindings.repository,
            scope = context.scope,
            internationalEnabled = context.bindings.state.other.internationalizationEnabled
        )
    },
    SettingsCard.HomeExplore to { context ->
        SettingsPersonalizationExploreCard(context.scope, context.bindings.state.other.internationalizationEnabled)
    }
)

internal val DownloadCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.DownloadQuality to { SettingsDownloadQualityContent() },
    SettingsCard.DownloadTasks to { context -> SettingsDownloadTasksContent(context.onOpenDownloadManager) },
    SettingsCard.DownloadFolder to { DownloadFolderCard(it) }
)

internal val StorageCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.StorageLimit to { context ->
        StorageCacheLimitSetting(
            maxCacheSizeBytes = context.bindings.state.other.storage.maxCacheSizeBytes,
            onMaxCacheSizeBytesChange = context.bindings.storageActions.onMaxCacheSizeBytesChange
        )
    },
    SettingsCard.StorageCleanup to { context -> StorageCleanupSettings(context.storage) }
)

internal val NetworkCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.NetworkConnection to { context ->
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_card_network_connection),
            description = stringResource(CoreCommonR.string.settings_card_network_connection_desc)
        )
        NetworkSettingsSection(
            repository = context.bindings.repository,
            bypassSystemProxy = context.bindings.state.other.storage.bypassProxy,
            onBypassSystemProxyChange = context.bindings.storageActions.onBypassProxyChange
        )
    },
    SettingsCard.NetworkTraffic to {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_card_network_traffic),
            description = stringResource(CoreCommonR.string.settings_card_network_traffic_desc)
        )
        SettingsTrafficManagementSection()
    },
    SettingsCard.NetworkMcp to { context -> ListeningMcpSettings(context.bindings.repository) }
)

internal val GeneralCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.GeneralBasics to { context ->
        AutoSettingsSwitchItems(
            context.preferences,
            context.scope,
            AutoSettingsKeys.HAPTIC_FEEDBACK_ENABLED,
            AutoSettingsKeys.LOCAL_LIBRARY_AUTO_REFRESH_ENABLED,
            AutoSettingsKeys.ALWAYS_RECORD_LOGS_ENABLED
        )
    }
)

internal val LanguageCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.LanguageBasics to { LanguageCard(it) },
    SettingsCard.LanguageDiscovery to {
        MiuixSettingsSectionIntro(title = stringResource(AppR.string.youtube_content_page))
        YouTubeContentSettingsSection()
    }
)

@Composable
private fun StartCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_personalization_start_section),
        description = stringResource(CoreCommonR.string.settings_personalization_start_section_desc)
    )
    SettingChoiceRow(
        key = AutoSettingsKeys.DEFAULT_START_DESTINATION,
        value = stringResource(
            CoreCommonR.string.settings_default_start_screen_desc, context.homeStart.destinationLabel
        ),
        icon = rememberVectorPainter(Icons.Outlined.Home),
        onClick = { context.dialogs.startDestination = true }
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.AUTO_SHOW_KEYBOARD,
        AutoSettingsKeys.EXPLORE_SEARCH_HISTORY_ENABLED
    )
}

@Composable
private fun DownloadFolderCard(context: SettingsCardContext) {
    val storage = context.bindings.state.other.storage
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_storage_download_section),
        description = stringResource(CoreCommonR.string.settings_storage_download_section_desc)
    )
    DownloadDirectorySettings(
        directory = context.downloadDirectory,
        isCustomDirectory = !storage.downloadDirectoryUri.isNullOrBlank()
    )
    DownloadFileNameSetting(
        savedTemplate = storage.downloadFileNameTemplate,
        onTemplateChange = context.bindings.storageActions.onDownloadFileNameTemplateChange
    )
}

@Composable
private fun LanguageCard(context: SettingsCardContext) {
    val international = context.bindings.state.other.internationalizationEnabled
    LanguageSettingItem(
        modifier = Modifier.settingsHighlightTarget("manual:language"),
        onLanguageChanged = context.bindings.environment.onLanguageChanged
    )
    ListItem(
        modifier = Modifier.settingsHighlightTarget("manual:internationalization").toggleable(
            value = international,
            role = Role.Switch,
            onValueChange = context.bindings.appearanceActions.onInternationalizationEnabledChange
        ),
        leadingContent = {
            SettingIcon(
                key = "internationalization",
                painter = painterResource(CoreCommonR.drawable.ic_i18n),
                contentDescription = stringResource(CoreCommonR.string.settings_internationalization)
            )
        },
        headlineContent = { Text(stringResource(CoreCommonR.string.settings_internationalization)) },
        supportingContent = { Text(stringResource(CoreCommonR.string.settings_internationalization_desc)) },
        trailingContent = { MiuixSettingsSwitch(checked = international, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
    YouTubeLocaleSettingsSection(enabled = international)
    AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.YOUTUBE_ENABLED)
}
