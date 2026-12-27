package moe.ouom.neriplayer.ui.component.overlay

import moe.ouom.neriplayer.ui.component.common.NeriSheetDragHandle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog as MaterialAlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.component.focus.focusRing
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.navigation.LocalPredictiveBackPreviewEnabled

internal val LocalOverlaySurfaceScale = compositionLocalOf { 1f }

internal fun shouldScaleOverlaySurface(surfaceScale: Float): Boolean =
    abs(surfaceScale - 1f) > 0.001f

internal fun resolveScaledOverlaySurfaceMaxWidth(
    availableWidthPx: Int,
    minimumWidthPx: Int,
    surfaceScale: Float
): Int {
    if (availableWidthPx == Constraints.Infinity) {
        return availableWidthPx
    }
    val normalizedScale = if (surfaceScale.isFinite()) {
        surfaceScale.coerceAtLeast(0f)
    } else {
        1f
    }
    return (availableWidthPx * normalizedScale)
        .roundToInt()
        .coerceIn(minimumWidthPx, availableWidthPx)
}

/**
 * 两遍都按同一个宽度量弹窗的内容
 *
 * 系统每次排版都先按 320dp 量一遍，嫌窄再按真正的宽度量一遍。输入框记下的宽度一变就要重新排版，
 * 两遍不一样宽时它永远停不下来，所以第一遍也按见过的最大宽度量
 */
@Composable
private fun Modifier.steadyWidth(): Modifier {
    val widest = remember(LocalConfiguration.current) { intArrayOf(0) }
    return layout { measurable, constraints ->
        widest[0] = maxOf(widest[0], constraints.maxWidth)
        val placeable = measurable.measure(constraints.copy(maxWidth = widest[0]))
        layout(constraints.constrainWidth(placeable.width), placeable.height) { placeable.place(0, 0) }
    }
}

@Composable
internal fun DensityScaledAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties? = null,
    neutralButton: @Composable (() -> Unit)? = null
) {
    if (!LocalPageOnScreen.current) return
    val surfaceScale = LocalOverlaySurfaceScale.current
    val compact = text != null && useCompactAlertLayout()
    val isClean = NeriDesign.isClean
    // 让系统在首帧前给 Material 浮窗定位，避免系统栏边距改变窗口高度后再次居中
    val windowProperties = properties ?: DialogProperties(
        decorFitsSystemWindows = !isClean,
        usePlatformDefaultWidth = !compact
    )
    // 让弹窗的可用高度跟随键盘，避免系统只平移到输入框而遮住底部操作
    val safeSurface = when {
        !windowProperties.decorFitsSystemWindows -> Modifier.safeDrawingPadding()
        properties == null -> Modifier.imePadding()
        else -> Modifier
    }
    val dialogModifier = safeSurface.steadyWidth().scaleOverlaySurfaceWidth(surfaceScale, windowProperties).then(modifier).focusRing()
    if (isClean) {
        CleanAlertDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = {
                ApplyOverlayWindowNavigationBarPolicy()
                confirmButton()
            },
            modifier = dialogModifier,
            dismissButton = dismissButton,
            icon = icon,
            title = title,
            text = text,
            properties = windowProperties,
            neutralButton = neutralButton,
            compact = compact
        )
        return
    }
    if (compact) {
        CompactMaterialAlertDialog(onDismissRequest, windowProperties, dialogModifier, shape, containerColor, tonalElevation) {
            CompactAlertContent(icon, title, text, iconContentColor, titleContentColor, textContentColor) {
                CompactMaterialActions(confirmButton, dismissButton, neutralButton)
            }
        }
        return
    }
    val localizedDismissButton = dismissButton?.let { localizedWindowContent(it) }
    val localizedNeutralButton = neutralButton?.let { localizedWindowContent(it) }
    MaterialAlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = localizedWindowContent {
            ApplyOverlayWindowNavigationBarPolicy()
            CompositionLocalProvider(LocalDialogButtonSlot provides DialogButtonSlot.Confirm, content = confirmButton)
        },
        modifier = dialogModifier,
        dismissButton = if (localizedNeutralButton != null) {
            {
                localizedDismissButton?.invoke()
                localizedNeutralButton()
            }
        } else {
            localizedDismissButton
        },
        icon = icon?.let { localizedWindowContent(it) },
        title = title?.let { localizedWindowContent(it) },
        text = text?.let { localizedWindowContent(it) },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = windowProperties
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DensityScaledModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    sheetGesturesEnabled: Boolean = true,
    // 显式接 tokens.sheetShape，让 sheet 圆角与 NeriDesign 体系同源。material3 的
    // ExpandedShape 目前派生自 MaterialTheme.shapes.extraLarge（Clean 下同为 30dp
    // 连续圆角，故两者等价），但不依赖这层内部映射，避免 material3 升级后圆角走样。
    shape: Shape = if (NeriDesign.isClean) NeriDesign.tokens.sheetShape else BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    tonalElevation: Dp = 0.dp,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: @Composable (() -> Unit)? = { NeriSheetDragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = {
        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Top)
    },
    properties: ModalBottomSheetProperties = ModalBottomSheetProperties(),
    content: @Composable ColumnScope.() -> Unit
) {
    if (!LocalPageOnScreen.current) return
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val dragHandleInteractionSource = remember { MutableInteractionSource() }

    val backBridge = remember { SheetNavigationEventBridge() }
    val previewEnabled = LocalPredictiveBackPreviewEnabled.current
    SideEffect { backBridge.previewEnabled = previewEnabled }
    DisposableEffect(backBridge) { onDispose(backBridge::dispose) }

    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides backBridge) {
        // 保持 Sheet 贴边，密度缩放由 LocalDensity 传递给内部内容
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier.focusRing(),
            sheetState = sheetState,
            sheetMaxWidth = sheetMaxWidth,
            sheetGesturesEnabled = sheetGesturesEnabled,
            shape = shape,
            containerColor = containerColor,
            contentColor = contentColor,
            tonalElevation = tonalElevation,
            scrimColor = scrimColor,
            // 绕过 Material 默认的 TooltipBox，避免按住把手时出现矩形遮罩
            dragHandle = null,
            contentWindowInsets = contentWindowInsets,
            properties = properties,
            content = {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalConfiguration provides configuration
                ) {
                    ApplyOverlayWindowNavigationBarPolicy()
                    SheetNavigationEventForwarding(backBridge)
                    if (dragHandle != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = dragHandleInteractionSource,
                                    indication = null
                                ) {
                                    scope.launch {
                                        when (sheetState.currentValue) {
                                            SheetValue.Expanded -> {
                                                sheetState.hide()
                                                if (!sheetState.isVisible) {
                                                    onDismissRequest()
                                                }
                                            }
                                            SheetValue.PartiallyExpanded -> sheetState.expand()
                                            SheetValue.Hidden -> sheetState.show()
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            dragHandle()
                        }
                    }
                    content()
                }
            }
        )
    }
}

@Composable
private fun Modifier.scaleOverlaySurfaceWidth(surfaceScale: Float, properties: DialogProperties): Modifier {
    if (!shouldScaleOverlaySurface(surfaceScale)) {
        return this
    }
    val hostWidth = LocalWindowInfo.current.containerSize.width
    val widthModifier = remember(
        hostWidth, LocalDensity.current, surfaceScale, properties.usePlatformDefaultWidth,
        properties.decorFitsSystemWindows
    ) {
        var unscaledWidth = 0
        Modifier.layout { measurable, constraints ->
            val width = if (constraints.hasBoundedWidth) {
                // 浮窗重测时可能传回卡片已缩放的宽度，同一宿主宽度只应用一次缩放
                unscaledWidth = maxOf(unscaledWidth, constraints.maxWidth)
                resolveScaledOverlaySurfaceMaxWidth(unscaledWidth, constraints.minWidth, surfaceScale)
                    .coerceAtMost(constraints.maxWidth)
            } else constraints.maxWidth
            val placeable = measurable.measure(constraints.copy(maxWidth = width))
            layout(placeable.width, placeable.height) {
                placeable.placeRelative(0, 0)
            }
        }
    }
    return then(widthModifier)
}
