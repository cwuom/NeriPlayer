package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.onEach
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.ui.component.common.StoredTab
import moe.ouom.neriplayer.ui.component.common.saveTabOrder
import moe.ouom.neriplayer.ui.region.expectedInternational
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting
import moe.ouom.neriplayer.ui.screen.mod.source.ModLibraryMethods
import moe.ouom.neriplayer.ui.screen.mod.source.MOD_TAB_ANCHOR
import moe.ouom.neriplayer.ui.screen.mod.source.MOD_TAB_PREFIX
import moe.ouom.neriplayer.ui.screen.mod.source.installedMods
import moe.ouom.neriplayer.ui.screen.mod.source.modTabIcon
import moe.ouom.neriplayer.ui.screen.mod.source.modTabLabel
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModTabs
import moe.ouom.neriplayer.ui.screen.mod.source.tabOrder
import moe.ouom.neriplayer.ui.screen.mod.source.tabOrderAfterReorder
import moe.ouom.neriplayer.ui.screen.podcast.rememberPodcastSetting

/** 媒体库的标签。[storageKey] 是持久化排序用的稳定标识，改名时不能跟着改 */
sealed class LibraryTab(@StringRes val labelResId: Int, override val storageKey: String) : StoredTab {
    data object LOCAL : LibraryTab(CoreCommonR.string.library_tab_local, "local")
    data object FAVORITE : LibraryTab(CoreCommonR.string.library_tab_favorite, "favorite")
    data object ROAMING : LibraryTab(CoreCommonR.string.local_roaming_tab, "roaming")
    data object MY_MUSIC : LibraryTab(CoreCommonR.string.server_my_music, "my_music")
    data object YTMUSIC : LibraryTab(CoreCommonR.string.library_tab_youtube_music, "youtube_music")
    data object NETEASE : LibraryTab(CoreCommonR.string.library_tab_netease, "netease")
    data object PODCAST : LibraryTab(CoreCommonR.string.podcast_tab, "podcast")
    data object NETEASEALBUM : LibraryTab(CoreCommonR.string.library_tab_netease_album, "netease_album")
    data object BILI : LibraryTab(CoreCommonR.string.library_tab_bilibili, "bilibili")
    data object QQMUSIC : LibraryTab(CoreCommonR.string.library_tab_qqmusic, "qqmusic")
    /** 每个模组音源各占一个，[tab] 是它的编号 */
    data class Mod(val tab: String) : LibraryTab(CoreCommonR.string.mod_source, MOD_TAB_PREFIX + tab)

    companion object {
        val entries: List<LibraryTab> get() = listOf(LOCAL, FAVORITE, ROAMING, MY_MUSIC, YTMUSIC, NETEASE, PODCAST, NETEASEALBUM, BILI, QQMUSIC)

        fun of(key: String): LibraryTab? =
            if (key.startsWith(MOD_TAB_PREFIX)) Mod(key.removePrefix(MOD_TAB_PREFIX)) else entries.firstOrNull { it.storageKey == key }

        /** 界面重建以后还停在原来的标签 */
        internal val Saver = Saver<LibraryTab?, String>(save = { it?.storageKey.orEmpty() }, restore = ::of)
    }
}

@Composable
internal fun libraryTabLabel(tab: LibraryTab): String =
    if (tab is LibraryTab.Mod) modTabLabel(tab.tab, *ModLibraryMethods) else stringResource(tab.labelResId)

/** 只有模组的标签可能带图标 */
@Composable
internal fun libraryTabIcon(tab: LibraryTab): ImageVector? = if (tab is LibraryTab.Mod) modTabIcon(tab.tab, *ModLibraryMethods) else null

/**
 * 媒体库标签的展示顺序：[customOrder] 里认得的标签排在前面，其余按默认顺序补在后面，
 * 这样以后新增的标签不会因为用户存过旧顺序而消失。[modTabs] 是各个模组标签的编号
 */
internal fun libraryTabDisplayOrder(
    isInternational: Boolean,
    youtubeEnabled: Boolean = true,
    customOrder: List<String> = emptyList(),
    modTabs: List<String> = emptyList(),
    signedOutTabs: Set<LibraryTab> = emptySet(),
    localOnly: Boolean = false,
    podcastEnabled: Boolean = true
): List<LibraryTab> {
    val mods = modTabs.map(LibraryTab::Mod)
    val hidden = when {
        localOnly -> OnlinePlatformTabs
        isInternational -> signedOutTabs
        else -> emptySet()
    } + listOfNotNull(
        LibraryTab.YTMUSIC.takeUnless { youtubeEnabled },
        LibraryTab.PODCAST.takeUnless { podcastEnabled }
    )
    val shown = (defaultLibraryTabs(isInternational) - hidden + mods).associateBy { it.storageKey }
    return tabOrder(customOrder.withRoaming(), defaultTabKeys(isInternational), mods.map { it.storageKey }).mapNotNull(shown::get)
}

/**
 * 把拖动后的可见标签顺序合并回完整顺序。YouTube 关闭、模组关着、或海外用户没登录网易云和 B 站时，
 * 对应的标签不可见，但要留在原位置，重新出现后用户的顺序不变。
 *
 * [customOrder] 为 null 表示已保存的顺序还没读出来，
 * 这时返回 null、不能保存，否则会用默认顺序覆盖用户的设置（包括隐藏标签的位置）。
 */
internal fun libraryTabOrderAfterReorder(
    isInternational: Boolean,
    customOrder: List<String>?,
    reorderedVisibleTabs: List<LibraryTab>,
    installedMods: Set<String> = emptySet()
): List<String>? = customOrder?.let {
    tabOrderAfterReorder(it.withRoaming(), defaultTabKeys(isInternational), reorderedVisibleTabs.map { tab -> tab.storageKey }, installedMods)
}

/** 只听本地音乐时收起来的标签。自己的音乐服务器和装的模组不算在线平台 */
private val OnlinePlatformTabs = setOf(
    LibraryTab.YTMUSIC, LibraryTab.NETEASE, LibraryTab.PODCAST, LibraryTab.NETEASEALBUM, LibraryTab.BILI, LibraryTab.QQMUSIC
)

private fun defaultLibraryTabs(isInternational: Boolean): List<LibraryTab> {
    val netease = listOf(LibraryTab.NETEASE, LibraryTab.PODCAST)
    val platforms = if (isInternational) listOf(LibraryTab.YTMUSIC) + netease else netease + LibraryTab.YTMUSIC
    return listOf(LibraryTab.LOCAL, LibraryTab.FAVORITE, LibraryTab.ROAMING) + platforms + listOf(LibraryTab.BILI, LibraryTab.MY_MUSIC)
}

/** 漫游是后来加的：在它之前排过顺序的，把它放在收藏旁边，而不是最后 */
private fun List<String>.withRoaming(): List<String> {
    val key = LibraryTab.ROAMING.storageKey
    val favorite = indexOf(LibraryTab.FAVORITE.storageKey)
    if (favorite < 0 || key in this) return this
    return take(favorite + 1) + key + drop(favorite + 1)
}

/** 最后的 [MOD_TAB_ANCHOR] 是没排过的模组标签的位置 */
private fun defaultTabKeys(isInternational: Boolean): List<String> = defaultLibraryTabs(isInternational).map { it.storageKey } + MOD_TAB_ANCHOR

/** [save] 返回是否保存成功，失败时标签栏退回已保存的顺序。 */
internal class LibraryTabOrder(
    val tabs: List<LibraryTab>,
    val loaded: Boolean,
    val customized: Boolean,
    val save: suspend (List<LibraryTab>) -> Boolean,
    val reset: suspend () -> Boolean
)

/** 上次读到的顺序，从歌单返回时先用它，免得标签先换位置再换回来 */
@Volatile
private var lastTabOrder: List<String>? = null

/**
 * 媒体库和个性化设置里的排序共用。[LibraryTabOrder.loaded] 为 false 时还有没读出来的，[LibraryTabOrder.tabs] 可能少了几个
 *
 * [international] 为 null 表示用户选的地区还没读出来，先按估计的来排
 */
@Composable
internal fun rememberLibraryTabOrder(international: Boolean?): LibraryTabOrder {
    val settings = AppContainer.settingsRepo
    val isInternational = international ?: expectedInternational()
    val youtubeEnabled by settings.youtubeEnabledFlow.collectAsStateWithLifecycle(initialValue = YouTubeFeatureGate.isEnabled())
    val podcastEnabled = rememberPodcastSetting()
    val localOnly = rememberLocalOnlySetting()
    val customOrder by remember(settings) { settings.libraryTabOrderFlow.onEach { lastTabOrder = it } }
        .collectAsStateWithLifecycle(initialValue = remember { lastTabOrder })
    val modTabs = rememberModTabs(*ModLibraryMethods)
    val signedOutTabs by rememberSignedOutLibraryTabs()
    return remember(international, isInternational, youtubeEnabled, podcastEnabled, localOnly, customOrder, modTabs, signedOutTabs) {
        LibraryTabOrder(
            tabs = libraryTabDisplayOrder(
                isInternational, youtubeEnabled, customOrder.orEmpty(), modTabs.orEmpty().map { it.id }, signedOutTabs.orEmpty(), localOnly, podcastEnabled == true
            ),
            loaded = listOf(international, podcastEnabled, customOrder, signedOutTabs, modTabs).none { it == null },
            customized = !customOrder.isNullOrEmpty(),
            save = { reordered ->
                val order = libraryTabOrderAfterReorder(isInternational, customOrder, reordered, installedMods())
                order != null && saveTabOrder("LibraryTabOrder") { settings.setLibraryTabOrder(order) }
            },
            reset = { saveTabOrder("LibraryTabOrder") { settings.setLibraryTabOrder(emptyList()) } }
        )
    }
}
