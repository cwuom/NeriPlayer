package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsBackgroundImageDraft
import moe.ouom.neriplayer.ui.screen.tab.settings.home.SettingsHomeSections
import moe.ouom.neriplayer.ui.screen.tab.settings.home.SettingsHomeStartPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.cards
import moe.ouom.neriplayer.ui.screen.tab.settings.page.miuixSettingsSectionCardItem
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.DownloadDirectoryStoragePort
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.SettingsStorageControls
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostBindings

/** What a card draws from; one instance serves every page. */
@Stable
internal class SettingsCardContext(
    val bindings: AppSettingsHostBindings,
    val preferences: AutoSettingsRepository,
    val scope: CoroutineScope,
    val dialogs: SettingsDialogState,
    val homeStart: SettingsHomeStartPresentation,
    val background: SettingsBackgroundImageControls,
    val customFont: SettingsCustomFontControls,
    val downloadDirectory: DownloadDirectoryStoragePort,
    val storage: SettingsStorageControls,
    val onOpenDownloadManager: () -> Unit
)

internal class SettingsBackgroundImageControls(
    val draft: SettingsBackgroundImageDraft,
    val onPick: () -> Unit,
    val onClear: () -> Unit
)

internal class SettingsCustomFontControls(
    val importing: Boolean,
    val onPick: () -> Unit,
    val onClear: () -> Unit
)

/** Dialogs that belong to the settings screen as a whole; a row only asks for them to be shown. */
@Stable
internal class SettingsDialogState(
    gitHubConfig: MutableState<Boolean>,
    webDavConfig: MutableState<Boolean>
) {
    var gitHubConfig by gitHubConfig
    var webDavConfig by webDavConfig
    var clearGitHubConfig by mutableStateOf(false)
    var clearWebDavConfig by mutableStateOf(false)
    var startDestination by mutableStateOf(false)
    var colorPicker by mutableStateOf(false)
    var uiScale by mutableStateOf(false)
}

@Composable
internal fun rememberSettingsDialogState(): SettingsDialogState {
    // 这两个表单里有填到一半的地址和令牌，进程重建后仍要回到表单
    val gitHubConfig = rememberSaveable { mutableStateOf(false) }
    val webDavConfig = rememberSaveable { mutableStateOf(false) }
    return remember(gitHubConfig, webDavConfig) { SettingsDialogState(gitHubConfig, webDavConfig) }
}

internal typealias SettingsCardContent = @Composable (SettingsCardContext) -> Unit

/** How each card is drawn. Pages that lay themselves out (accounts, backup, about…) are not listed. */
internal val SettingsCardContents: Map<SettingsCard, SettingsCardContent> =
    PlaybackCards + AudioQualityCards + UsbExclusiveCards + SpatialCards + LyricsCards + ExternalLyricsCards + AiCards +
        ThemeCards + NowPlayingCards + HomeCards + MotionCards + DownloadCards + StorageCards + NetworkCards +
        GeneralCards + LanguageCards

internal fun LazyListScope.settingsCards(page: SettingsPage, context: SettingsCardContext) {
    page.cards.forEach { card ->
        val content = SettingsCardContents[card] ?: return@forEach
        if (!card.isShown(context)) return@forEach
        // 首页交给模组时这里不止一张卡，合成一项才不会打乱搜索结果滚动到第几项
        if (card == SettingsCard.HomeSections) item(key = card.name) { SettingsHomeSections(Modifier.animateItem()) { content(context) } }
        else miuixSettingsSectionCardItem(key = card.name) { content(context) }
    }
}

private fun SettingsCard.isShown(context: SettingsCardContext): Boolean = when (this) {
    SettingsCard.LanguageDiscovery -> context.bindings.state.other.internationalizationEnabled
    else -> true
}
