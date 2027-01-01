package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Public
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.DeviceRegion
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartStyleDefaults
import moe.ouom.neriplayer.data.model.settings.home.ContentRegion
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.component.settings.LanguageSettingItem
import moe.ouom.neriplayer.ui.region.contentRegionLabel
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.FavoriteHeartSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationExploreCard
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationHomeCard
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationLibraryCard
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.rememberHomeModSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.download.SettingsDownloadQualityContent
import moe.ouom.neriplayer.ui.screen.tab.settings.component.download.SettingsDownloadTasksContent
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.DownloadDirectorySettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.DownloadFileNameSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.StorageCacheLimitSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.StorageCleanupSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.traffic.SettingsTrafficManagementSection
import moe.ouom.neriplayer.ui.screen.tab.settings.content.ContentChoice
import moe.ouom.neriplayer.ui.screen.tab.settings.content.YouTubeContentSettingsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.content.YouTubeLocaleSettingsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.network.ListeningMcpSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.network.NetworkSettingsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.settings.AutoSettingsSwitchItems

internal val HomeCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.HomeStart to { StartCard(it) },
    SettingsCard.HomeSongTitles to { context ->
        AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.SHOW_SONG_SUBTITLES)
    },
    SettingsCard.FavoriteHeart to { context -> FavoriteHeartCard(context) },
    SettingsCard.HomeSections to { context ->
        SettingsPersonalizationHomeCard(
            internationalEnabled = context.bindings.state.other.internationalizationEnabled,
            // 只听本地音乐时首页不是因为栏目关光了才隐藏的，不显示那条提示
            homeStartAvailable = context.homeStart.available || !context.homeStart.exploreAvailable,
            state = context.bindings.state.other.homeCards,
            actions = context.bindings.homeActions,
            mods = rememberHomeModSettings()
        )
    },
    SettingsCard.HomeLibrary to { context ->
        SettingsPersonalizationLibraryCard(context.scope, context.bindings.state.other.internationalizationEnabled)
    },
    SettingsCard.HomeExplore to { context ->
        SettingsPersonalizationExploreCard(context.scope, context.bindings.state.other.internationalizationEnabled)
    }
)

@Composable
private fun FavoriteHeartCard(context: SettingsCardContext) {
    val repository = context.bindings.repository
    val filled by repository.favoriteHeartFilledFlow.collectAsStateWithLifecycle(initialValue = true)
    val colorHex by repository.favoriteHeartColorFlow.collectAsStateWithLifecycle(
        initialValue = FavoriteHeartStyleDefaults.DEFAULT_COLOR_HEX
    )
    val source by repository.favoriteHeartSourceFlow.collectAsStateWithLifecycle(initialValue = FavoriteHeartSource.BOTH)
    FavoriteHeartSettings(
        filled = filled,
        colorHex = colorHex,
        source = source,
        onFilledChange = { value -> context.scope.launch { repository.setFavoriteHeartFilled(value) } },
        onColorChange = { hex -> context.scope.launch { repository.setFavoriteHeartColor(hex) } },
        onSourceChange = { value ->
            context.scope.launch {
                repository.setFavoriteHeartSource(value)
                // 口径包含网易云红心时，确保网易云红心 ID 已只读加载（不依赖收藏写入目标）
                if (value != FavoriteHeartSource.LOCAL) AppContainer.neteaseFavoriteSync.refreshLikedIds()
            }
        }
    )
}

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
            AutoSettingsKeys.LOCAL_ONLY_MODE,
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
        AutoSettingsKeys.EXPLORE_SEARCH_HISTORY_ENABLED,
        AutoSettingsKeys.NETEASE_PODCAST_ENABLED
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
    val other = context.bindings.state.other
    val detectedMainland by DeviceRegion.mainlandChina.collectAsStateWithLifecycle()
    LanguageSettingItem(
        modifier = Modifier.settingsHighlightTarget("manual:language"),
        onLanguageChanged = context.bindings.environment.onLanguageChanged
    )
    ContentRegionSetting(
        region = other.contentRegion,
        detectedInternational = detectedMainland == false,
        onRegionChange = context.bindings.appearanceActions.onContentRegionChange
    )
    YouTubeLocaleSettingsSection(enabled = other.internationalizationEnabled)
    AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.YOUTUBE_ENABLED)
}

@Composable
internal fun ContentRegionSetting(
    region: ContentRegion,
    detectedInternational: Boolean,
    onRegionChange: (ContentRegion) -> Unit
) {
    ContentChoice(
        modifier = Modifier.settingsHighlightTarget("manual:content_region"),
        icon = Icons.Outlined.Public,
        title = stringResource(CoreCommonR.string.settings_content_region),
        selected = region.name,
        choices = listOf(
            ContentRegion.AUTOMATIC.name to stringResource(
                CoreCommonR.string.content_region_automatic,
                stringResource(contentRegionLabel(detectedInternational))
            ),
            ContentRegion.MAINLAND_CHINA.name to stringResource(contentRegionLabel(international = false)),
            ContentRegion.INTERNATIONAL.name to stringResource(contentRegionLabel(international = true))
        )
    ) { selected -> onRegionChange(ContentRegion.valueOf(selected)) }
}
