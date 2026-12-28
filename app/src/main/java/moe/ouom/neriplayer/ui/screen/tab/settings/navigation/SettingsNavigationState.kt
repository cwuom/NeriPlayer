package moe.ouom.neriplayer.ui.screen.tab.settings.navigation

import android.content.res.Configuration
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.ui.navigation.MainTabReselectEffect
import moe.ouom.neriplayer.ui.navigation.MainTabReselectRequests
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.navigation.scrollMainTabToTop
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.screen.tab.library.rememberSignedOutLibraryTabs
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.signedOutSyncSettingKeys
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsSearchEntry
import moe.ouom.neriplayer.ui.screen.tab.settings.page.backTargetPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.buildSettingsSearchEntries
import moe.ouom.neriplayer.ui.screen.tab.settings.page.destination
import moe.ouom.neriplayer.ui.screen.tab.settings.page.resolveSettingsSearchHighlightTarget
import moe.ouom.neriplayer.ui.screen.tab.settings.page.searchSettingsEntries
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsSearchScrollAnchor
import moe.ouom.neriplayer.ui.settings.rememberUnavailableSettingKeys
import moe.ouom.neriplayer.ui.settings.SettingsHighlight
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostEnvironment
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP

internal fun initialSettingsPage(splitLayout: Boolean): SettingsPage? =
    if (splitLayout) SettingsPage.General else null

internal fun shouldUseTabletSettingsTransitions(smallestScreenWidthDp: Int): Boolean =
    smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP

internal fun shouldUseSettingsSplitLayout(
    smallestScreenWidthDp: Int,
    windowWidth: Dp
): Boolean = shouldUseTabletSettingsTransitions(smallestScreenWidthDp) && windowWidth >= 840.dp

/**
 * Clean pages drop the hero card: the large top bar title already names the page.
 * About draws its own brand hero, so it never takes the generic one.
 */
internal fun shouldShowSettingsDetailHeader(page: SettingsPage, clean: Boolean = false): Boolean =
    page != SettingsPage.Accounts && page != SettingsPage.About && page != SettingsPage.ModDetail && !clean

/** Search anchors count the header as item 0; shift them when the header is not rendered. */
internal fun settingsDetailListIndex(anchorIndex: Int, page: SettingsPage, clean: Boolean): Int =
    if (shouldShowSettingsDetailHeader(page) && !shouldShowSettingsDetailHeader(page, clean)) {
        (anchorIndex - 1).coerceAtLeast(0)
    } else {
        anchorIndex
    }

internal fun ensureSplitSettingsPage(splitLayout: Boolean, page: SettingsPage?): SettingsPage? =
    page ?: initialSettingsPage(splitLayout)

internal fun pendingSettingsNavigationForPage(
    activePage: SettingsPage?,
    pending: PendingSettingsSearchNavigation?
): PendingSettingsSearchNavigation? = pending?.takeIf { it.page == activePage }

internal fun canNavigateBackFromSettingsPage(
    activePage: SettingsPage?,
    splitLayout: Boolean
): Boolean = activePage != null && (!splitLayout || activePage.backTargetPage() != null)

internal fun settingsSearchResultsState(
    entries: List<SettingsSearchEntry>,
    queryState: State<String>
): State<List<SettingsSearchEntry>> = derivedStateOf {
    searchSettingsEntries(entries, queryState.value, limit = 8)
}

@Composable
private fun rememberSettingsSearchResults(
    queryState: State<String>,
    internationalEnabled: Boolean
): State<List<SettingsSearchEntry>> {
    val resources = LocalResources.current
    val signedOutKeys = if (internationalEnabled) {
        signedOutSyncSettingKeys(rememberSignedOutLibraryTabs().value.orEmpty())
    } else {
        emptySet()
    }
    val unavailableKeys = rememberUnavailableSettingKeys() + signedOutKeys
    val configurations = Configuration(LocalConfiguration.current) to Configuration(resources.configuration)
    // 宿主 Context 身份不变时，搜索文案和关键词也必须随语言配置刷新
    val searchEntries = remember(resources, configurations, internationalEnabled, unavailableKeys) {
        buildSettingsSearchEntries(resources, internationalEnabled, unavailableKeys)
    }
    return remember(searchEntries) {
        settingsSearchResultsState(searchEntries, queryState)
    }
}

@Composable
private fun rememberInitialSettingsPageState(): MutableState<SettingsPage?> =
    rememberSaveable { mutableStateOf(null) }

@Composable
private fun settingsSplitLayout(): Boolean {
    // 手机播放页旋转时设置仍在底层组合，不能因此改写当前设置页
    return shouldUseSettingsSplitLayout(
        LocalConfiguration.current.smallestScreenWidthDp, currentWindowWidthDp()
    )
}

@OptIn(ExperimentalMaterial3Api::class)
internal class SettingsNavigationState(
    val splitLayout: Boolean,
    val activePageState: MutableState<SettingsPage?>,
    val homeTopAppBarState: TopAppBarState,
    val homeListState: LazyListState,
    val detailTopAppBarStates: Map<SettingsPage, TopAppBarState>,
    val detailListStates: Map<SettingsPage, LazyListState>,
    val searchQueryState: MutableState<String>,
    val highlightTargetState: MutableState<String?>,
    val highlightPulseState: MutableIntState,
    private val searchRequestIdState: MutableIntState,
    private val pendingNavigationState: MutableState<PendingSettingsSearchNavigation?>,
    private val searchResultsState: State<List<SettingsSearchEntry>>,
    private val dynamicColor: Boolean,
    private val mobileDataFollowDefaultAudioQuality: Boolean,
    private val hasCustomBackground: Boolean,
    private val cleanStyle: Boolean = false,
    private val homeShortcut: MutableState<SettingsPage?> = mutableStateOf(null),
    private val rowTarget: MutableState<SettingsPage?> = mutableStateOf(null),
    private val rowOrigin: MutableState<SettingsPage?> = mutableStateOf(null)
) {
    val searchResults: List<SettingsSearchEntry>
        get() = searchResultsState.value

    var activePage: SettingsPage?
        get() = ensureSplitSettingsPage(splitLayout, activePageState.value)?.destination
        set(value) {
            val destination = value?.destination
            if (homeShortcut.value != destination) homeShortcut.value = null
            if (rowTarget.value == destination) rowTarget.value = null
            activePageState.value = destination
        }

    /**
     * Where Back leads from a page: its fixed parent, else the page whose row opened it, else the home.
     * A row is forgotten only when its page is opened again, so the answer holds while the page animates out.
     */
    val backTargetOf: (SettingsPage) -> SettingsPage? = { page ->
        page.backTargetPage() ?: rowOrigin.value.takeIf { rowTarget.value == page }
    }

    val backTarget: SettingsPage?
        get() = activePage?.let(backTargetOf)

    val showSplitDetailBackButton: Boolean
        get() = homeShortcut.value != null || backTarget != null

    val canNavigateBack: Boolean
        get() = showSplitDetailBackButton || canNavigateBackFromSettingsPage(activePage, splitLayout)

    /** What the rows of a page call to open another page; Back from there returns to the page of the row. */
    val openPage: (SettingsPage) -> Unit = { page -> openFromRow(page.destination) }

    private fun openFromRow(page: SettingsPage) {
        val from = activePage
        // 转场期间连点同一行时目标页已经打开，再记一次会让它返回到自己
        if (page == from) return
        activePage = page
        rowTarget.value = page
        rowOrigin.value = from
    }

    fun homeShortcutEffect(
        visible: Boolean,
        environment: AppSettingsHostEnvironment
    ): suspend CoroutineScope.() -> Unit = {
        consumeHomeShortcut(visible, environment.requestedPage, environment.onPageRequestConsumed)
    }

    fun consumeHomeShortcut(visible: Boolean, page: SettingsPage?, onConsumed: () -> Unit) {
        if (!visible) {
            homeShortcut.value = null
        } else if (page != null) {
            activePage = page
            homeShortcut.value = activePage
            onConsumed()
        }
    }

    fun navigateBackFromPage(onReturnHome: () -> Unit) {
        val fromHome = homeShortcut.value != null
        homeShortcut.value = null
        navigateBack()
        if (fromHome) onReturnHome()
    }

    fun navigateBack() {
        activePage = backTarget
    }

    /** 回到设置首页；分栏时首页仍带默认详情页，已在该状态时返回 false 交给调用方回顶部 */
    fun returnToRoot(): Boolean {
        if (activePage == initialSettingsPage(splitLayout)?.destination) return false
        activePage = null
        return true
    }

    /** 重选设置 Tab：先回设置首页，已在首页时滚回顶部并展开顶部栏 */
    suspend fun handleReselect() {
        if (!returnToRoot()) {
            scrollMainTabToTop(homeTopAppBarState) { homeListState.scrollToTopForReselect() }
        }
    }

    fun highlight() = SettingsHighlight(
        targetId = highlightTargetState.value,
        pulse = highlightPulseState.intValue,
        onFinished = ::clearHighlight
    )

    fun clearHighlight() {
        highlightTargetState.value = null
    }

    fun selectSearchResult(entry: SettingsSearchEntry) {
        val targetId = resolveSettingsSearchHighlightTarget(
            entry = entry,
            dynamicColor = dynamicColor,
            mobileDataFollowDefaultAudioQuality = mobileDataFollowDefaultAudioQuality,
            hasCustomBackground = hasCustomBackground
        )
        activePage = entry.page
        clearHighlight()
        searchRequestIdState.intValue += 1
        pendingNavigationState.value = PendingSettingsSearchNavigation(
            page = entry.page,
            targetId = targetId,
            requestId = searchRequestIdState.intValue
        )
    }

    suspend fun completePendingNavigation(pending: PendingSettingsSearchNavigation) {
        clearHighlight()
        val detailListState = detailListStates.getValue(pending.page)
        val anchor = settingsSearchScrollAnchor(pending.page, pending.targetId)
        val itemIndex = settingsDetailListIndex(anchor.itemIndex, pending.page, cleanStyle)
        withFrameNanos { }
        withFrameNanos { }
        snapshotFlow { detailListState.layoutInfo.totalItemsCount }
            .first { it > itemIndex }
        detailListState.scrollToItem(itemIndex)
        withFrameNanos { }
        detailListState.scrollToItem(itemIndex)
        highlightTargetState.value = pending.targetId
        highlightPulseState.intValue = pending.requestId
        pendingNavigationState.value = null
    }
}

internal class SettingsSearchScrollOwner(
    private val queryState: MutableState<String>,
    private val scrollToStart: suspend () -> Unit
) {
    suspend fun observe() {
        snapshotFlow { queryState.value }.collectLatest { query ->
            if (query.isNotBlank()) scrollToStart()
        }
    }
}

@Composable
private fun ObserveSettingsSearchScroll(
    queryState: MutableState<String>,
    listState: LazyListState
) {
    MiniPlayerRevealOnPageChange { queryState.value.isBlank() }
    val owner = SettingsSearchScrollOwner(queryState) { listState.scrollToItem(0) }
    LaunchedEffect(listState) { owner.observe() }
}

@Composable
private fun CompletePendingSettingsNavigation(
    pending: PendingSettingsSearchNavigation?,
    navigation: SettingsNavigationState
) {
    if (pending != null) {
        CompletePendingSettingsNavigationEffect(
            PendingSettingsNavigationAction(pending, navigation)
        )
    }
}

private class PendingSettingsNavigationAction(
    val pending: PendingSettingsSearchNavigation,
    private val navigation: SettingsNavigationState
) {
    val effect: suspend CoroutineScope.() -> Unit = { execute() }

    suspend fun execute() {
        navigation.completePendingNavigation(pending)
    }
}

@Composable
private fun CompletePendingSettingsNavigationEffect(
    action: PendingSettingsNavigationAction
) {
    LaunchedEffect(action.pending, block = action.effect)
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun rememberSettingsNavigationState(
    listState: LazyListState,
    dynamicColor: Boolean,
    mobileDataFollowDefaultAudioQuality: Boolean,
    backgroundImageUri: String?,
    splitLayout: Boolean = settingsSplitLayout(),
    internationalEnabled: Boolean,
    reselectRequests: MainTabReselectRequests? = null
): SettingsNavigationState {
    val activePageState = rememberInitialSettingsPageState()
    val homeTopAppBarState = rememberTopAppBarState()
    val detailTopAppBarStates = SettingsPage.entries.associateWith { rememberTopAppBarState() }
    val detailListStates = SettingsPage.entries.associateWith {
        rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    }
    val searchQueryState = rememberSaveable { mutableStateOf("") }
    val highlightTargetState = rememberSaveable { mutableStateOf<String?>(null) }
    val highlightPulseState = rememberSaveable { mutableIntStateOf(0) }
    val searchRequestIdState = rememberSaveable { mutableIntStateOf(0) }
    val pendingNavigationState = remember { mutableStateOf<PendingSettingsSearchNavigation?>(null) }
    val searchResultsState = rememberSettingsSearchResults(searchQueryState, internationalEnabled)
    val navigation = SettingsNavigationState(
        splitLayout = splitLayout,
        activePageState = activePageState,
        homeTopAppBarState = homeTopAppBarState,
        homeListState = listState,
        detailTopAppBarStates = detailTopAppBarStates,
        detailListStates = detailListStates,
        searchQueryState = searchQueryState,
        highlightTargetState = highlightTargetState,
        highlightPulseState = highlightPulseState,
        searchRequestIdState = searchRequestIdState,
        pendingNavigationState = pendingNavigationState,
        searchResultsState = searchResultsState,
        dynamicColor = dynamicColor,
        mobileDataFollowDefaultAudioQuality = mobileDataFollowDefaultAudioQuality,
        hasCustomBackground = backgroundImageUri != null,
        cleanStyle = NeriDesign.isClean,
        homeShortcut = rememberSaveable { mutableStateOf(null) },
        rowTarget = rememberSaveable { mutableStateOf(null) },
        rowOrigin = rememberSaveable { mutableStateOf(null) }
    )

    // 分栏时默认显示通用页只是展示兜底，不写回状态，窗口变窄后仍回到设置首页
    ObserveSettingsSearchScroll(searchQueryState, listState)
    MainTabReselectEffect(reselectRequests, navigation) { it.handleReselect() }
    val eligiblePendingNavigation = pendingSettingsNavigationForPage(
        navigation.activePage, pendingNavigationState.value
    )
    CompletePendingSettingsNavigation(eligiblePendingNavigation, navigation)
    return navigation
}

/** 单独成一个组合范围：设置页是否可见随标签切换变化，不该让整个设置页重组 */
@Composable
internal fun SettingsHomeShortcutEffect(
    navigation: SettingsNavigationState,
    environment: AppSettingsHostEnvironment
) {
    val visible = environment.settingsVisible()
    LaunchedEffect(
        visible, environment.requestedPage,
        block = navigation.homeShortcutEffect(visible, environment)
    )
}
