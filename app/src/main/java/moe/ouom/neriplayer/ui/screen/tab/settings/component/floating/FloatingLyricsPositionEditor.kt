package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import moe.ouom.neriplayer.ui.component.control.Button
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.control.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import moe.ouom.neriplayer.activity.TemporaryOrientationHost
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_LANDSCAPE_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_MAX_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.MIN_FLOATING_LYRICS_MAX_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsPositionX
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsPositionY
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsWidthDp
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private val HandleTouchWidth = 28.dp
private val CenterSnapDistance = 12.dp
private val BlockShape = RoundedCornerShape(10.dp)

/**
 * 全屏实景调整：按目标方向锁定屏幕，歌词按真实尺寸绘制，直接拖动摆放位置、拖两侧手柄改宽度。
 * 位置用与悬浮窗相同的比例保存，转屏或换设备尺寸后仍落在相对位置。
 */
@Composable
internal fun FloatingLyricsPositionEditor(
    preferences: FloatingLyricsPreferences,
    landscape: Boolean,
    onChange: (FloatingLyricsPreferences) -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    onOverlayHiddenChange: (Boolean) -> Unit = FloatingLyricsOverlayManager::setTemporarilyHidden
) {
    var draft by remember { mutableStateOf(preferences) }
    val latestOnOverlayHiddenChange by rememberUpdatedState(onOverlayHiddenChange)
    DisposableEffect(Unit) {
        latestOnOverlayHiddenChange(true)
        onDispose { latestOnOverlayHiddenChange(false) }
    }
    var touched by remember { mutableStateOf(false) }
    val appContext = LocalContext.current.applicationContext
    val configuration = LocalConfiguration.current
    val overlayDensity = remember(appContext, configuration) { Density(appContext) }
    fun update(next: FloatingLyricsPreferences) {
        draft = next.normalized()
        touched = true
        onChange(draft)
    }
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        LockScreenOrientation(landscape)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.88f))
        ) {
            // 平板等会忽略方向请求，此时按目标方向画一块等比缩小的屏幕
            val matches = (maxWidth > maxHeight) == landscape || maxWidth == maxHeight
            val screenWidth = if (matches) maxWidth else maxHeight
            val screenHeight = if (matches) maxHeight else maxWidth
            val scale = if (matches) 1f else min(maxWidth / screenWidth, maxHeight / screenHeight) * 0.92f
            val uiDensity = LocalDensity.current
            val screenWidthPx = with(uiDensity) { screenWidth.toPx() }
            val screenHeightPx = with(uiDensity) { screenHeight.toPx() }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .requiredSize(screenWidth, screenHeight)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .then(
                        if (matches) {
                            Modifier
                        } else {
                            Modifier.border(2.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(24.dp))
                        }
                    )
            ) {
                // 悬浮窗按应用 resources 的密度换算尺寸，不受应用内 UI 缩放影响，画布要和它一致
                CompositionLocalProvider(LocalDensity provides overlayDensity) {
                    PositionCanvas(
                        preferences = draft.copy(lineSpacingScale = preferences.lineSpacingScale),
                        landscape = landscape,
                        screenWidthPx = screenWidthPx,
                        screenHeightPx = screenHeightPx,
                        onChange = ::update
                    )
                }
            }
            val blockInLowerHalf = resolveFloatingLyricsPositionY(draft, landscape) > 0.5f
            val panelBias by animateFloatAsState(if (blockInLowerHalf) -1f else 1f, spring(), label = "editor_panel_bias")
            EditorPanel(
                preferences = draft,
                landscape = landscape,
                showHint = !touched,
                onCenter = { update(draft.withPosition(landscape, x = 0.5f)) },
                onReset = { update(draft.resetPlacement(landscape)) },
                onCancel = onCancel,
                onDone = onDone,
                modifier = Modifier
                    .align(BiasAlignment(0f, panelBias))
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp)
            )
        }
    }
}

@Composable
private fun LockScreenOrientation(landscape: Boolean) {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity, landscape) {
        val orientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        }
        val host = activity as? TemporaryOrientationHost
        val original = activity.requestedOrientation
        if (host != null) host.setTemporaryOrientation(orientation) else activity.requestedOrientation = orientation
        onDispose {
            if (host != null) host.setTemporaryOrientation(null) else activity.requestedOrientation = original
        }
    }
}

@Composable
private fun PositionCanvas(
    preferences: FloatingLyricsPreferences,
    landscape: Boolean,
    screenWidthPx: Float,
    screenHeightPx: Float,
    onChange: (FloatingLyricsPreferences) -> Unit
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    // 手势给的是屏幕位移，offset 和两侧手柄都从 Start 起算
    val horizontalSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val accent = MaterialTheme.colorScheme.primary
    val handlePx = with(density) { HandleTouchWidth.toPx() }
    val snapPx = with(density) { CenterSnapDistance.toPx() }
    val maxWidthDp = min(
        if (landscape) MAX_FLOATING_LYRICS_LANDSCAPE_WIDTH_DP else MAX_FLOATING_LYRICS_MAX_WIDTH_DP,
        screenWidthPx / density.density
    )
    val minWidthDp = min(MIN_FLOATING_LYRICS_MAX_WIDTH_DP, maxWidthDp)
    val widthDp = resolveFloatingLyricsWidthDp(preferences, landscape).coerceIn(minWidthDp, maxWidthDp)
    var blockHeightPx by remember { mutableFloatStateOf(0f) }
    var snapped by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    val geometry = EditorGeometry(
        screenWidthPx = screenWidthPx,
        screenHeightPx = screenHeightPx,
        blockWidthPx = widthDp * density.density,
        blockHeightPx = blockHeightPx
    )
    val left = resolveFloatingLyricsPositionX(preferences, landscape) * geometry.rangeX
    val top = resolveFloatingLyricsPositionY(preferences, landscape) * geometry.rangeY
    // 手势协程只启动一次，靠这些最新值计算，避免拖动中途闭包拿到旧位置
    val latestPreferences by rememberUpdatedState(preferences)
    val latestGeometry by rememberUpdatedState(geometry)
    val latestLeft by rememberUpdatedState(left)
    val latestTop by rememberUpdatedState(top)

    Canvas(Modifier.fillMaxSize()) {
        val step = 48.dp.toPx()
        val gridColor = Color.White.copy(alpha = 0.06f)
        var x = step
        while (x < size.width) {
            drawLine(gridColor, Offset(x, 0f), Offset(x, size.height))
            x += step
        }
        var y = step
        while (y < size.height) {
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y))
            y += step
        }
        if (snapped) {
            drawLine(accent, Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), 2.dp.toPx())
        }
    }
    Box(
        modifier = Modifier
            .offset { IntOffset((left - handlePx).roundToInt(), top.roundToInt()) }
            // 手柄的触摸区在歌词框外侧，不允许父布局把它们算进宽度里挤窄歌词
            .wrapContentWidth(align = Alignment.Start, unbounded = true)
            .width(widthDp.dp + HandleTouchWidth * 2)
            .onSizeChanged { blockHeightPx = it.height.toFloat() }
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = HandleTouchWidth)
                .fillMaxWidth()
                .background(accent.copy(alpha = if (dragging) 0.16f else 0.08f), BlockShape)
                .border(1.5.dp, accent.copy(alpha = 0.9f), BlockShape)
                .pointerInput(landscape, horizontalSign) {
                    var rawLeft = 0f
                    var rawTop = 0f
                    detectDragGestures(
                        onDragStart = {
                            rawLeft = latestLeft
                            rawTop = latestTop
                            dragging = true
                        },
                        onDragEnd = {
                            dragging = false
                            snapped = false
                        },
                        onDragCancel = {
                            dragging = false
                            snapped = false
                        }
                    ) { change, amount ->
                        change.consume()
                        rawLeft = accumulateEditorDrag(rawLeft, amount.x * horizontalSign, latestGeometry.rangeX)
                        rawTop = accumulateEditorDrag(rawTop, amount.y, latestGeometry.rangeY)
                        val move = resolveEditorMove(rawLeft, rawTop, latestGeometry, snapPx)
                        if (move.snappedToCenter && !snapped) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        snapped = move.snappedToCenter
                        onChange(latestPreferences.withPosition(landscape, move.fractionX, move.fractionY))
                    }
                }
        ) {
            FloatingLyricsLines(preferences = preferences, modifier = Modifier.fillMaxWidth())
        }
        val handleShift = resolveEditorHandleShift(left, geometry.blockWidthPx, handlePx, geometry.screenWidthPx)
        for (fromStart in listOf(true, false)) {
            ResizeHandle(
                accent = accent,
                modifier = Modifier
                    .align(if (fromStart) Alignment.CenterStart else Alignment.CenterEnd)
                    .offset {
                        val shift = if (fromStart) handleShift.startPx else handleShift.endPx
                        IntOffset(shift.roundToInt(), 0)
                    }
                    .pointerInput(landscape, fromStart, horizontalSign) {
                        var startLeft = 0f
                        var startWidth = 0f
                        var delta = 0f
                        detectHorizontalDragGestures(
                            onDragStart = {
                                startLeft = latestLeft
                                startWidth = latestGeometry.blockWidthPx
                                delta = 0f
                                dragging = true
                            },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false }
                        ) { change, amount ->
                            change.consume()
                            delta += amount * horizontalSign
                            val resize = resolveEditorResize(
                                startLeftPx = startLeft,
                                startWidthPx = startWidth,
                                deltaPx = delta,
                                fromStartEdge = fromStart,
                                minWidthPx = minWidthDp * density.density,
                                maxWidthPx = maxWidthDp * density.density,
                                screenWidthPx = latestGeometry.screenWidthPx
                            )
                            delta = resize.appliedDeltaPx
                            val nextWidthDp = resize.widthPx / density.density
                            onChange(
                                latestPreferences
                                    .withWidth(landscape, nextWidthDp)
                                    .withPosition(landscape, x = resize.fractionX)
                            )
                        }
                    }
            )
        }
    }
}

@Composable
private fun ResizeHandle(accent: Color, modifier: Modifier) {
    val label = stringResource(CoreCommonR.string.settings_floating_lyrics_editor_resize_handle)
    Box(
        modifier = modifier
            .width(HandleTouchWidth)
            .height(56.dp)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(width = 6.dp, height = 32.dp)
                .background(accent, RoundedCornerShape(3.dp))
        )
    }
}

@Composable
private fun EditorPanel(
    preferences: FloatingLyricsPreferences,
    landscape: Boolean,
    showHint: Boolean,
    onCenter: () -> Unit,
    onReset: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier
) {
    Surface(
        modifier = modifier.widthIn(max = 520.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 6.dp
    ) {
        // 只有“完成”会保存位置，矮窗口放不下时要能滚到它
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        if (landscape) {
                            CoreCommonR.string.settings_floating_lyrics_editor_title_landscape
                        } else {
                            CoreCommonR.string.settings_floating_lyrics_editor_title_portrait
                        }
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(
                        CoreCommonR.string.settings_floating_lyrics_editor_values,
                        (resolveFloatingLyricsPositionX(preferences, landscape) * 100f).roundToInt(),
                        (resolveFloatingLyricsPositionY(preferences, landscape) * 100f).roundToInt(),
                        resolveFloatingLyricsWidthDp(preferences, landscape).roundToInt()
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            AnimatedVisibility(visible = showHint, enter = fadeIn(), exit = fadeOut()) {
                Text(
                    text = stringResource(CoreCommonR.string.settings_floating_lyrics_editor_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onCancel) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OutlinedButton(onClick = onCenter) {
                        Text(
                            stringResource(CoreCommonR.string.settings_floating_lyrics_editor_center),
                            textAlign = TextAlign.Center
                        )
                    }
                    OutlinedButton(onClick = onReset) {
                        Text(stringResource(CoreCommonR.string.action_reset))
                    }
                    Button(onClick = onDone) {
                        Text(stringResource(CoreCommonR.string.action_done))
                    }
                }
            }
        }
    }
}

internal data class EditorGeometry(
    val screenWidthPx: Float,
    val screenHeightPx: Float,
    val blockWidthPx: Float,
    val blockHeightPx: Float
) {
    val rangeX: Float get() = (screenWidthPx - blockWidthPx).coerceAtLeast(0f)
    val rangeY: Float get() = (screenHeightPx - blockHeightPx).coerceAtLeast(0f)
}

internal data class EditorMove(val fractionX: Float, val fractionY: Float, val snappedToCenter: Boolean)

internal data class EditorResize(val widthPx: Float, val fractionX: Float, val appliedDeltaPx: Float)

internal data class EditorHandleShift(val startPx: Float, val endPx: Float)

/** 歌词贴边或占满屏幕时手柄会落到屏幕外，把它们挪回屏幕内压在歌词边缘上，保证还能抓住缩窄 */
internal fun resolveEditorHandleShift(
    leftPx: Float,
    blockWidthPx: Float,
    handlePx: Float,
    screenWidthPx: Float
): EditorHandleShift {
    val startX = leftPx - handlePx
    val endX = leftPx + blockWidthPx
    return EditorHandleShift(
        startPx = (-startX).coerceAtLeast(0f),
        endPx = (screenWidthPx - endX - handlePx).coerceAtMost(0f)
    )
}

/** 累计位移在边界处截断，否则拖出界后要先把多拖的量拖回来，歌词才会动 */
internal fun accumulateEditorDrag(rawPx: Float, deltaPx: Float, rangePx: Float): Float =
    (rawPx + deltaPx).coerceIn(0f, rangePx.coerceAtLeast(0f))

/** 拖动按累计位移计算，吸附只影响显示位置，手指继续拖出阈值就能脱离中线 */
internal fun resolveEditorMove(
    rawLeftPx: Float,
    rawTopPx: Float,
    geometry: EditorGeometry,
    snapDistancePx: Float
): EditorMove {
    val left = rawLeftPx.coerceIn(0f, geometry.rangeX)
    val centerLeft = geometry.rangeX / 2f
    val snapped = geometry.rangeX > 0f && abs(rawLeftPx - centerLeft) <= snapDistancePx
    val finalLeft = if (snapped) centerLeft else left
    return EditorMove(
        fractionX = if (geometry.rangeX > 0f) finalLeft / geometry.rangeX else 0.5f,
        fractionY = if (geometry.rangeY > 0f) rawTopPx.coerceIn(0f, geometry.rangeY) / geometry.rangeY else 0f,
        snappedToCenter = snapped
    )
}

/** 拖哪边的手柄就固定另一边，宽度受上下限和屏幕宽度约束 */
internal fun resolveEditorResize(
    startLeftPx: Float,
    startWidthPx: Float,
    deltaPx: Float,
    fromStartEdge: Boolean,
    minWidthPx: Float,
    maxWidthPx: Float,
    screenWidthPx: Float
): EditorResize {
    val upper = min(maxWidthPx, screenWidthPx).coerceAtLeast(minWidthPx)
    val startRight = startLeftPx + startWidthPx
    val width = if (fromStartEdge) {
        (startWidthPx - deltaPx).coerceIn(minWidthPx, min(upper, startRight))
    } else {
        (startWidthPx + deltaPx).coerceIn(minWidthPx, min(upper, screenWidthPx - startLeftPx))
    }
    val left = if (fromStartEdge) startRight - width else startLeftPx
    val range = (screenWidthPx - width).coerceAtLeast(0f)
    return EditorResize(
        widthPx = width,
        fractionX = if (range > 0f) (left / range).coerceIn(0f, 1f) else 0.5f,
        appliedDeltaPx = if (fromStartEdge) startWidthPx - width else width - startWidthPx
    )
}

private fun FloatingLyricsPreferences.withPosition(
    landscape: Boolean,
    x: Float? = null,
    y: Float? = null
): FloatingLyricsPreferences = if (landscape) {
    copy(landscapePositionX = x ?: landscapePositionX, landscapePositionY = y ?: landscapePositionY)
} else {
    copy(positionX = x ?: positionX, positionY = y ?: positionY)
}

private fun FloatingLyricsPreferences.withWidth(landscape: Boolean, widthDp: Float): FloatingLyricsPreferences =
    if (landscape) copy(landscapeMaxWidthDp = widthDp) else copy(maxWidthDp = widthDp)

private fun FloatingLyricsPreferences.resetPlacement(landscape: Boolean): FloatingLyricsPreferences {
    val defaults = FloatingLyricsPreferences()
    return withPosition(landscape, defaults.positionX, defaults.positionY).withWidth(landscape, defaults.maxWidthDp)
}
