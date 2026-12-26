package moe.ouom.neriplayer.ui.navigation

import android.content.res.Configuration
import androidx.compose.material3.LocalTextStyle
import moe.ouom.neriplayer.ui.component.common.MorphIcon
import moe.ouom.neriplayer.ui.component.navigation.cleanSelectedTabIcon
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.BottomBarLayoutInsets
import moe.ouom.neriplayer.ui.banner.OfflineModeBottomBanner
import moe.ouom.neriplayer.ui.component.navigation.isNeriNavigationDestinationSelected
import moe.ouom.neriplayer.ui.component.navigation.resolveBottomBarFallbackScrimAlpha
import moe.ouom.neriplayer.ui.component.navigation.resolveBottomBarSelectionAlpha
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassController
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.resolveBottomBarLayoutInsets
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP
import moe.ouom.neriplayer.util.platform.isCarUiMode
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconImage
import moe.ouom.neriplayer.ui.playback.visual.mod.modNavIcon

internal val AppNavigationRailWidth = 96.dp
private val AppNavigationRailMinWindowWidth = 840.dp
private val CarNavigationRailMinWindowWidth = AppNavigationRailWidth + 320.dp

// 在选择侧栏前消费剩余的水平安全区，侧栏内部不会再扣一次
internal fun Modifier.carNavigationInsets(uiMode: Int, safeDrawing: WindowInsets): Modifier =
    if (isCarUiMode(uiMode)) windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Horizontal)) else this

internal fun shouldUseAppNavigationRail(
    smallestScreenWidthDp: Int,
    availableWidth: Dp,
    uiMode: Int = Configuration.UI_MODE_TYPE_NORMAL,
    availableHeight: Dp = Dp.Infinity
): Boolean = if (isCarUiMode(uiMode) && availableWidth > availableHeight) {
    // 横屏车机把底栏让给列表，侧栏旁至少要放得下一列小屏手机的内容
    availableWidth >= CarNavigationRailMinWindowWidth
} else {
    smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP && availableWidth >= AppNavigationRailMinWindowWidth
}

internal fun resolveAppNavigationLayoutInsets(
    useNavigationRail: Boolean,
    baseBlurRequested: Boolean,
    bottomBarInset: Dp,
    reservedMiniPlayerHeight: Dp
): BottomBarLayoutInsets = if (useNavigationRail) {
    // 侧栏宿主已经消费系统底部安全区，页面只需要给迷你播放器留位置
    BottomBarLayoutInsets(0.dp, reservedMiniPlayerHeight, 0.dp)
} else {
    resolveBottomBarLayoutInsets(baseBlurRequested, bottomBarInset, reservedMiniPlayerHeight)
}

@Composable
internal fun AppAdaptiveNavigationContent(
    useNavigationRail: Boolean,
    showNowPlaying: () -> Boolean,
    offlineMode: Boolean,
    railContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val safeModifier = if (useNavigationRail) {
        modifier.windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        )
    } else modifier
    Row(safeModifier) {
        if (useNavigationRail) {
            NavigationRailSlot(showNowPlaying, railContent)
        }
        Column(
            Modifier.weight(1f).fillMaxHeight().testTag("appNavigationContent")
        ) {
            Box(Modifier.fillMaxWidth().weight(1f)) { content() }
            if (useNavigationRail) {
                RailOfflineBanner { offlineMode && !showNowPlaying() }
            }
        }
    }
}

/** 侧栏由播放覆盖层自然盖住，避免覆盖层入场前突然消失或退出时突然出现 */
@Composable
private fun NavigationRailSlot(showNowPlaying: () -> Boolean, content: @Composable () -> Unit) {
    val covered = showNowPlaying()
    Box(
        Modifier
            .width(AppNavigationRailWidth)
            .fillMaxHeight()
            // 只在盖住时关掉；平时设成 true 会让侧栏容器自己也能接焦点
            .focusProperties { if (covered) canFocus = false }
            .pointerInput(covered) {
                if (covered) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                }
            }
            .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)
    ) {
        content()
    }
}

@Composable
private fun RailOfflineBanner(visible: () -> Boolean) {
    AnimatedVisibility(visible = visible()) { OfflineModeBottomBanner() }
}

@Composable
internal fun AppNavigationRail(
    presentation: AppBottomBarPresentation,
    onMainTabSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val selectAlpha = resolveBottomBarSelectionAlpha(
        presentation.hasCustomBackground,
        presentation.alwaysUseNewTabStyle
    )
    val scrimAlpha = resolveBottomBarFallbackScrimAlpha(
        selectAlpha,
        LocalAdvancedGlassController.current.isBaseBlurRequested
    )
    val clean = NeriDesign.isClean
    val currentDestination = presentation.currentDestination()
    val fallbackColor = if (clean) {
        MaterialTheme.colorScheme.surfaceContainerLow.copy(
            alpha = if (LocalHasCustomBackground.current) 0.62f else 0.94f
        )
    } else {
        MaterialTheme.colorScheme.background.copy(alpha = scrimAlpha)
    }
    AdvancedGlassSurface(
        // 侧栏只覆盖背景，右栏的页面 backdrop 不在侧栏的采样范围内
        role = AdvancedGlassRole.NavigationRail,
        modifier = modifier.width(AppNavigationRailWidth).fillMaxHeight().testTag("appNavigationRail"),
        fallbackColor = fallbackColor,
        tintColor = if (clean) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        }
    ) {
        NavigationRail(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).testTag("appNavigationItemsViewport")) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = maxHeight)
                        .padding(vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
                ) {
                    presentation.items.forEach { (destination, icon) ->
                        val label = stringResource(destination.labelResId)
                        val selected = isNeriNavigationDestinationSelected(currentDestination, destination)
                        NavigationRailItem(
                            selected = selected,
                            onClick = {
                                context.performHapticFeedback()
                                onMainTabSelected(destination.route)
                            },
                            icon = {
                                val railIcon = if (clean && selected) {
                                    cleanSelectedTabIcon(destination) ?: icon
                                } else {
                                    icon
                                }
                                val custom = modNavIcon(destination)
                                if (custom != null) ModIconImage(custom, label, selected = selected)
                                else MorphIcon(railIcon, 24.dp, label)
                            },
                            modifier = Modifier.testTag("appNavigationItem_${destination.route}"),
                            label = {
                                if (selected || clean) {
                                    Text(label, modifier = Modifier.testTag("appNavigationLabel_${destination.route}"),
                                        style = if (clean) MaterialTheme.typography.labelSmall else LocalTextStyle.current,
                                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }
                            },
                            alwaysShowLabel = clean,
                            colors = if (clean) NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ) else NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        }
    }
}
