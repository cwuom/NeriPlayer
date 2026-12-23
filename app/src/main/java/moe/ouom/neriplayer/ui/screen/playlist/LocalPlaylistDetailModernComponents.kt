package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.History
import androidx.compose.runtime.State
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.Checklist
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.screen.mod.place.ModSubjectCards
import moe.ouom.neriplayer.util.format.formatPlayCount
import kotlin.math.roundToInt

internal const val PLAYLIST_HEADER_KEY = "header"
internal const val PLAYLIST_ACTIONS_KEY = "playlist_actions"
internal const val LOCAL_PLAYLIST_HEADER_KEY = PLAYLIST_HEADER_KEY
internal const val LOCAL_PLAYLIST_ACTIONS_KEY = PLAYLIST_ACTIONS_KEY
internal const val LOCAL_PLAYLIST_METADATA_PROCESSING_KEY = "metadata_processing_card"
internal val PlaylistModernHeroHeight = 122.dp
internal val PlaylistModernHeroSearchHeight = 190.dp
internal val PlaylistModernHeroSearchFieldOffset = 106.dp

private val PlaylistActionBarHeight = 48.dp
private val PlaylistPlayPillMaxWidth = 320.dp

private val PlaylistActionSheetCornerRadius = 28.dp
private val PlaylistActionSheetShape = RoundedCornerShape(
    topStart = PlaylistActionSheetCornerRadius,
    topEnd = PlaylistActionSheetCornerRadius,
    bottomEnd = 0.dp,
    bottomStart = 0.dp
)

internal val LOCAL_PLAYLIST_FIXED_ITEM_KEYS = setOf(
    LOCAL_PLAYLIST_HEADER_KEY,
    LOCAL_PLAYLIST_ACTIONS_KEY,
    LOCAL_PLAYLIST_METADATA_PROCESSING_KEY
)

internal fun resolveLocalPlaylistPlayingItemIndex(
    songIndex: Int,
    metadataProcessingVisible: Boolean
): Int {
    return resolveLocalPlaylistSongListIndex(songIndex, metadataProcessingVisible)
}

internal fun resolveLocalPlaylistSongListIndex(
    songIndex: Int,
    metadataProcessingVisible: Boolean
): Int {
    return resolvePlaylistSongItemIndex(
        songIndex = songIndex,
        fixedItemCount = 2 + if (metadataProcessingVisible) 1 else 0
    )
}

internal fun resolvePlaylistSongItemIndex(
    songIndex: Int,
    fixedItemCount: Int = 2
): Int {
    if (songIndex < 0) return -1
    return songIndex + fixedItemCount.coerceAtLeast(0)
}

internal fun resolvePlaylistPlaybackStartIndex(
    songCount: Int,
    shuffleEnabled: Boolean,
    randomIndex: Int
): Int {
    if (songCount <= 0) return -1
    return if (shuffleEnabled) randomIndex.coerceIn(0, songCount - 1) else 0
}

internal fun shouldEnableLocalPlaylistQuickExport(songCount: Int): Boolean {
    return songCount > 0
}

internal fun localPlaylistRepeatModeLabelRes(repeatMode: Int): Int {
    return playlistRepeatModeLabelRes(repeatMode)
}

internal fun playlistRepeatModeLabelRes(repeatMode: Int): Int {
    return when (repeatMode) {
        Player.REPEAT_MODE_ALL -> CoreCommonR.string.playlist_mode_repeat_all
        Player.REPEAT_MODE_ONE -> CoreCommonR.string.playlist_mode_repeat_one
        else -> CoreCommonR.string.playlist_mode_repeat_off
    }
}

internal fun resolvePlaylistChromeCollapseProgress(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    expandedHeroHeightPx: Int
): Float {
    if (firstVisibleItemIndex > 0) return 1f
    if (expandedHeroHeightPx <= 0) return 0f
    return (firstVisibleItemScrollOffsetPx.toFloat() / expandedHeroHeightPx)
        .coerceIn(0f, 1f)
}

@Composable
internal fun rememberPlaylistChromeCollapseProgress(listState: LazyListState, heroHeight: Dp, twoPane: Boolean): State<Float> {
    val fallbackHeightPx = with(LocalDensity.current) { heroHeight.roundToPx() }
    return remember(listState, fallbackHeightPx, twoPane) {
        derivedStateOf {
            if (twoPane) return@derivedStateOf 1f
            val firstIndex = listState.firstVisibleItemIndex
            // 头部已经滚出屏幕后，只需观察它何时重新出现。
            if (firstIndex > 0) return@derivedStateOf 1f
            val heightPx = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }?.size
                ?: fallbackHeightPx
            resolvePlaylistChromeCollapseProgress(firstIndex, listState.firstVisibleItemScrollOffset, heightPx)
        }
    }
}

internal fun interpolatePlaylistDp(
    start: Dp,
    end: Dp,
    fraction: Float
): Dp {
    val progress = fraction.coerceIn(0f, 1f)
    return start + (end - start) * progress
}

@Composable
internal fun PlaylistModernHeroHeader(
    displayName: String,
    coverUrl: String?,
    subtitle: String,
    offlineMode: Boolean,
    height: Dp,
    metaItems: List<PlaylistHeroMeta>? = null,
    coverContentDescription: String = displayName,
    actionsRevealProgress: Float = 1f,
    actions: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val resolvedMetaItems = metaItems ?: remember(subtitle) { playlistHeroMetaFromSubtitle(subtitle) }
    val normalizedCoverModel = normalizeLocalPlaylistHeaderCoverModel(coverUrl)
    val visualColors = rememberPlaylistHeroVisualColors(
        coverUrl = coverUrl,
        offlineMode = offlineMode
    )

    // 背景图模式也用实色头部, 封面色和标题不受背景图干扰
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .background(visualColors.background)
    ) {
        val clean = NeriDesign.isClean
        val configuration = LocalConfiguration.current
        val inPane = LocalPlaylistHeroInPane.current
        val coverPlaceholderColor = lerp(visualColors.background, Color.White, 0.12f)
        val wide = !inPane && configuration.screenWidthDp >= PlaylistWideHeroMinWidthDp
        // 横屏平板高度有限, 封面按屏高封顶, 首屏仍能露出播放按钮和第一首歌
        val maxCoverByHeight = (configuration.screenHeightDp * PlaylistHeroCoverMaxHeightFraction).dp
        val heroCoverRequest = remember(context, normalizedCoverModel, offlineMode) {
            playlistHeroCoverRequest(context, normalizedCoverModel, offlineMode)
        }
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = PlaylistWideContentMaxWidth)
                .fillMaxWidth()
                .padding(
                    start = 20.dp,
                    // 侧栏卡片里封面四周留白一致, 顶部不再贴着卡片上沿
                    top = if (inPane) 20.dp else 8.dp,
                    end = 20.dp,
                    // 侧栏里操作区和头部同色相连, 只留胶囊和按钮之间的正常间距
                    bottom = if (inPane) 4.dp else if (clean) 24.dp else 22.dp
                )
        ) {
            if (inPane) {
                // 平板侧栏里竖排: 封面铺满侧栏宽度, 标题在下, 两种风格只差封面圆角
                PlaylistCleanHeroIdentity(
                    displayName = displayName,
                    metaItems = resolvedMetaItems,
                    placeholderColor = coverPlaceholderColor,
                    coverRequest = heroCoverRequest,
                    coverContentDescription = coverContentDescription,
                    coverSize = PlaylistPaneCoverSize
                        .coerceAtMost((configuration.screenHeightDp * PlaylistPaneCoverMaxHeightFraction).dp),
                    materialCover = !clean
                )
            } else if (clean) {
                PlaylistCleanHeroIdentity(
                    displayName = displayName,
                    metaItems = resolvedMetaItems,
                    placeholderColor = coverPlaceholderColor,
                    coverRequest = heroCoverRequest,
                    coverContentDescription = coverContentDescription,
                    coverSize = (if (wide) 220.dp else 188.dp).coerceAtMost(maxCoverByHeight)
                )
            } else {
                PlaylistMaterialHeroIdentity(
                    displayName = displayName,
                    metaItems = resolvedMetaItems,
                    placeholderColor = coverPlaceholderColor,
                    coverRequest = heroCoverRequest,
                    coverContentDescription = coverContentDescription,
                    coverSize = (if (wide) 168.dp else 124.dp).coerceAtMost(maxCoverByHeight)
                )
            }
            CompositionLocalProvider(LocalPlaylistHeroVisualColors provides visualColors) {
                if (actions != null) {
                    Box(
                        modifier = Modifier
                            .clipToBounds()
                            .layout { measurable, constraints ->
                                // 完整测量输入框，只展开槽位高度，避免首帧撑满自适应头部
                                val placeable = measurable.measure(constraints.copy(minHeight = 0))
                                val revealedHeight = (placeable.height * actionsRevealProgress.coerceIn(0f, 1f)).roundToInt()
                                layout(placeable.width, constraints.constrainHeight(revealedHeight)) {
                                    placeable.placeRelative(0, 0)
                                }
                            }
                            .padding(top = PlaylistHeroSearchTopPadding)
                    ) {
                        actions()
                    }
                }
            }
        }
    }
}

/** 本地歌单头部: 时长, 首数, 播放量各一枚胶囊; 播放量只显示数字, 读屏读完整说法 */
@Composable
internal fun localPlaylistHeroMeta(
    totalDurationText: String,
    songCount: Int,
    playCountText: String
): List<PlaylistHeroMeta> {
    val songCountText = pluralStringResource(CoreCommonR.plurals.playlist_meta_song_count, songCount, songCount)
    val playCountDescription = stringResource(CoreCommonR.string.playlist_meta_play_count, playCountText)
    return remember(totalDurationText, songCountText, playCountText, playCountDescription) {
        listOf(
            PlaylistHeroMeta(text = totalDurationText, icon = Icons.Rounded.Schedule),
            PlaylistHeroMeta(text = songCountText, icon = Icons.Rounded.MusicNote),
            PlaylistHeroMeta(
                text = playCountText,
                icon = Icons.Rounded.Headphones,
                contentDescription = playCountDescription
            )
        )
    }
}

@Composable
internal fun LocalPlaylistHeroHeader(
    displayName: String,
    headerCover: String?,
    totalDurationText: String,
    songCount: Int,
    playCount: Long,
    offlineMode: Boolean,
    height: Dp,
    actionsRevealProgress: Float = 1f,
    actions: (@Composable () -> Unit)? = null
) {
    val playCountText = formatPlayCount(LocalContext.current, playCount)
    PlaylistModernHeroHeader(
        displayName = displayName,
        coverUrl = headerCover,
        subtitle = stringResource(
            CoreCommonR.string.local_playlist_total_duration,
            totalDurationText,
            songCount,
            playCountText
        ),
        offlineMode = offlineMode,
        height = height,
        metaItems = localPlaylistHeroMeta(totalDurationText, songCount, playCountText),
        actionsRevealProgress = actionsRevealProgress,
        actions = actions
    )
}

@Composable
internal fun PlaylistModernActionSheet(
    coverUrl: String?,
    offlineMode: Boolean,
    modifier: Modifier = Modifier,
    shape: Shape = PlaylistActionSheetShape,
    cornerGapHeight: Dp = PlaylistActionSheetCornerRadius,
    hasCustomBackground: Boolean = false,
    /** 模组的卡片跟在操作区下面 */
    subject: ModSubject.Collection? = null,
    content: @Composable () -> Unit
) {
    val visualColors = rememberPlaylistHeroVisualColors(
        coverUrl = coverUrl,
        offlineMode = offlineMode
    )
    if (LocalPlaylistHeroInPane.current) {
        // 平板侧栏: 操作区直接铺在头部色上, 和封面标题连成一张卡, 不再叠一层带圆角的玻璃 sheet
        val onHero = visualColors.copy(controlContent = Color.White)
        CompositionLocalProvider(LocalPlaylistHeroVisualColors provides onHero) {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .background(visualColors.background)
                    .padding(bottom = 10.dp)
            ) {
                content()
                ModSubjectCards(subject, offlineMode = offlineMode)
            }
        }
        return
    }
    val fallbackColor = playlistModernSheetFallbackColor(hasCustomBackground)
    val tintColor = playlistModernSheetTintColor(hasCustomBackground)
    val glassEnabled = hasCustomBackground || !playlistModernUsesDarkSurface()
    CompositionLocalProvider(LocalPlaylistHeroVisualColors provides visualColors) {
        Box(
            modifier = modifier
                .fillMaxWidth()
        ) {
            PlaylistActionSheetCornerGapLayer(
                shape = shape,
                color = visualColors.background,
                gapHeight = cornerGapHeight
            )
            AdvancedGlassSurface(
                role = AdvancedGlassRole.PlaylistSheet,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(),
                shape = shape,
                fallbackColor = fallbackColor,
                tintColor = tintColor,
                enabled = glassEnabled,
                // 操作栏只采样场景背景。没有壁纸时，模糊纯色不会改变像素。
                sampleBackdrop = hasCustomBackground
            ) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Column(modifier = Modifier.widthIn(max = PlaylistWideContentMaxWidth).fillMaxWidth()) {
                        content()
                        ModSubjectCards(subject, inset = 20.dp, offlineMode = offlineMode)
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.PlaylistActionSheetCornerGapLayer(
    shape: Shape,
    color: Color,
    gapHeight: Dp
) {
    Box(
        modifier = Modifier
            .matchParentSize()
            .drawWithCache {
                val cornerGapHeightPx = gapHeight.toPx().coerceIn(0f, size.height)
                val gapPath = Path().apply {
                    addRect(Rect(0f, 0f, size.width, cornerGapHeightPx))
                }
                val sheetPath = Path().apply {
                    addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache))
                }
                val cornerGapPath = Path.combine(
                    operation = PathOperation.Difference,
                    path1 = gapPath,
                    path2 = sheetPath
                )
                onDrawBehind {
                    drawPath(
                        path = cornerGapPath,
                        color = color
                    )
                }
            }
    )
}

@Composable
internal fun PlaylistModernListItemSurface(
    coverUrl: String?,
    offlineMode: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val visualColors = rememberPlaylistHeroVisualColors(coverUrl, offlineMode)
    CompositionLocalProvider(LocalPlaylistHeroVisualColors provides visualColors) {
        // 宽屏上背景照常铺满, 行内容限宽居中, 避免时长和菜单被甩到屏幕最右
        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = PlaylistWideContentMaxWidth)
                    .fillMaxWidth(),
                content = content
            )
        }
    }
}

/** Content column of playlist details on wide windows; phones are narrower and never hit it */
internal val PlaylistWideContentMaxWidth = 880.dp

/**
 * 歌单操作栏: 左侧切换随机模式, 中间一枚带文字的主播放胶囊跟随模式, 右侧多选和更多;
 * Material 用胶囊和圆钮, Clean 用小圆角矩形, 循环模式和导出都收进更多菜单
 */
@Composable
internal fun PlaylistModernPlaybackActions(
    songCount: Int,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    modifier: Modifier = Modifier,
    onPlayInOrder: () -> Unit,
    onShufflePlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeatMode: () -> Unit,
    onExportToLocalPlaylist: () -> Unit,
    onEnterSelection: (() -> Unit)? = null,
    sortAction: PlaylistSortAction? = null,
    onOpenHistory: (() -> Unit)? = null,
    onRemoveFromLibrary: (() -> Unit)? = null
) {
    val clean = NeriDesign.isClean
    val canUseSongs = songCount > 0
    val visualColors = LocalPlaylistHeroVisualColors.current
    val onHero = LocalPlaylistHeroInPane.current
    // 侧栏里按钮落在深色头部上, 封面取色的强调色常和底色太近, 主按钮改用白底头部色字
    val accentColor = if (onHero) {
        Color.White
    } else {
        visualColors.readableAccentOr(MaterialTheme.colorScheme.primary)
    }
    val onAccentColor = if (onHero) {
        visualColors.backgroundOr(Color.Black)
    } else {
        resolvePlaylistContentColor(accentColor)
    }
    val shape = if (clean) PlaylistCleanActionShape else CircleShape
    var showMenu by remember { mutableStateOf(false) }

    PlaylistPlaybackBarLayout(
        spacing = 10.dp,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 8.dp),
        leading = {
            PlaylistGroupIconButton(
                imageVector = Icons.Outlined.Shuffle,
                contentDescription = stringResource(playlistShuffleModeLabelRes(shuffleEnabled)),
                enabled = canUseSongs,
                active = shuffleEnabled,
                shape = shape,
                onClick = onToggleShuffle
            )
        },
        pill = {
            PlaylistPlayButton(
                label = stringResource(playlistPlayLabelRes(shuffleEnabled)),
                icon = if (shuffleEnabled) Icons.Outlined.Shuffle else Icons.Filled.PlayArrow,
                enabled = canUseSongs,
                containerColor = accentColor,
                contentColor = onAccentColor,
                shape = shape,
                onClick = if (shuffleEnabled) onShufflePlay else onPlayInOrder,
                compactLabel = stringResource(playlistCompactPlayLabelRes(shuffleEnabled))
            )
        },
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (sortAction != null) {
                    PlaylistGroupIconButton(
                        imageVector = Icons.AutoMirrored.Outlined.Sort,
                        contentDescription = sortAction.contentDescription,
                        enabled = canUseSongs,
                        active = sortAction.active,
                        shape = shape,
                        onClick = sortAction.onClick
                    )
                }
                if (onEnterSelection != null) {
                    PlaylistGroupIconButton(
                        imageVector = Icons.Outlined.Checklist,
                        contentDescription = stringResource(CoreCommonR.string.playlist_multi_select),
                        enabled = canUseSongs,
                        shape = shape,
                        onClick = onEnterSelection
                    )
                }
                Box {
                    PlaylistGroupIconButton(
                        imageVector = Icons.Filled.MoreHoriz,
                        contentDescription = stringResource(CoreCommonR.string.playlist_playback_more_options),
                        shape = shape,
                        onClick = { showMenu = true }
                    )
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(playlistRepeatModeLabelRes(repeatMode))) },
                            leadingIcon = { Icon(playlistRepeatModeIcon(repeatMode), contentDescription = null) },
                            // 循环模式连续切换时保持菜单展开, 文字直接反映当前档位
                            onClick = onCycleRepeatMode
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(CoreCommonR.string.playlist_export_to_local)) },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, contentDescription = null)
                            },
                            enabled = shouldEnableLocalPlaylistQuickExport(songCount),
                            onClick = {
                                showMenu = false
                                onExportToLocalPlaylist()
                            }
                        )
                        if (onOpenHistory != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(AppR.string.playlist_history_open)) },
                                leadingIcon = { Icon(Icons.Outlined.History, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onOpenHistory()
                                }
                            )
                        }
                        if (onRemoveFromLibrary != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(AppR.string.local_library_remove)) },
                                leadingIcon = { Icon(Icons.Outlined.FolderOff, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    onRemoveFromLibrary()
                                }
                            )
                        }
                    }
                }
            }
        }
    )
}

/**
 * 主按钮放得下完整文字时排成一行; 放不下时先换短标签留在同一行,
 * 短标签也放不下（大字号或很窄的屏幕）才让主按钮独占一行, 次要按钮换到下一行
 */
@Composable
private fun PlaylistPlaybackBarLayout(
    spacing: Dp,
    modifier: Modifier,
    leading: @Composable () -> Unit,
    pill: @Composable () -> Unit,
    trailing: @Composable () -> Unit
) {
    Layout(
        contents = listOf(leading, pill, trailing),
        modifier = modifier
    ) { (leadingMeasurables, pillMeasurables, trailingMeasurables), constraints ->
        val gap = spacing.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val leadingPlaceables = leadingMeasurables.map { it.measure(loose) }
        val trailingPlaceables = trailingMeasurables.map { it.measure(loose) }
        val leadingWidth = leadingPlaceables.sumOf { it.width }
        val trailingWidth = trailingPlaceables.sumOf { it.width }
        val sideHeight = (leadingPlaceables + trailingPlaceables).maxOfOrNull { it.height } ?: 0
        // 主按钮的最大固有宽度对应完整标签，最小固有宽度对应短标签
        val fullNeeded = pillMeasurables.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        val compactNeeded = pillMeasurables.maxOfOrNull { it.minIntrinsicWidth(Constraints.Infinity) } ?: fullNeeded
        val sideWidth = leadingWidth + trailingWidth + gap * 2
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else sideWidth + fullNeeded
        // 平板单列时可用宽度很大, 主按钮封顶, 整组靠起始边排列
        val inlinePillWidth = (width - sideWidth).coerceAtMost(PlaylistPlayPillMaxWidth.roundToPx())
        val inline = inlinePillWidth > 0 && compactNeeded <= inlinePillWidth
        val pillWidth = if (inline) inlinePillWidth else width
        val pillPlaceables = pillMeasurables.map { it.measure(Constraints.fixedWidth(pillWidth)) }
        val pillHeight = pillPlaceables.maxOfOrNull { it.height } ?: 0
        val height = if (inline) maxOf(sideHeight, pillHeight) else pillHeight + gap + sideHeight
        layout(width, height) {
            if (inline) {
                var x = 0
                leadingPlaceables.forEach { it.placeRelative(x, (height - it.height) / 2); x += it.width }
                x += gap
                pillPlaceables.forEach { it.placeRelative(x, (height - it.height) / 2) }
                x += pillWidth + gap
                trailingPlaceables.forEach { it.placeRelative(x, (height - it.height) / 2); x += it.width }
            } else {
                pillPlaceables.forEach { it.placeRelative(0, 0) }
                val rowTop = pillHeight + gap
                var x = 0
                leadingPlaceables.forEach {
                    it.placeRelative(x, rowTop + (sideHeight - it.height) / 2)
                    x += it.width
                }
                var trailingX = width - trailingWidth
                trailingPlaceables.forEach {
                    it.placeRelative(trailingX, rowTop + (sideHeight - it.height) / 2)
                    trailingX += it.width
                }
            }
        }
    }
}

/** 主播放胶囊: 图标加一个短标签, 标签过长时省略而不挤压两侧按钮 */
@Composable
private fun PlaylistPlayButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compactLabel: String? = null
) {
    val context = LocalContext.current
    val tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f)
    Row(
        modifier = modifier
            .height(PlaylistActionBarHeight)
            .clip(shape)
            .background(if (enabled) containerColor else containerColor.copy(alpha = containerColor.alpha * 0.4f))
            .clickable(enabled = enabled, role = Role.Button) {
                context.performHapticFeedback()
                onClick()
            }
            .semantics { contentDescription = label }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        val style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
        if (compactLabel == null) {
            Text(text = label, style = style, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            PlaylistAdaptiveLabel(label = label, compactLabel = compactLabel, style = style, color = tint)
        }
    }
}

@Composable
private fun PlaylistGroupIconButton(
    imageVector: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    active: Boolean = false,
    shape: Shape = CircleShape,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val visualColors = LocalPlaylistHeroVisualColors.current
    val colorScheme = MaterialTheme.colorScheme
    val contentColor = visualColors.compactIconContentColor(colorScheme, enabled, active)
    val container = visualColors.compactIconContainerColor(colorScheme, active, LocalPlaylistHeroInPane.current)

    // 不用 IconButton: 它会把触控区撑到 48dp 并画出超出底色的水波纹, 相邻按钮按下时互相压住
    Box(
        modifier = Modifier
            .size(PlaylistActionBarHeight)
            .clip(shape)
            .background(container)
            .clickable(enabled = enabled, role = Role.Button) {
                context.performHapticFeedback()
                onClick()
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
    }
}

private val PlaylistCleanActionShape = RoundedCornerShape(14.dp)

private fun PlaylistHeroVisualColors?.compactIconContainerColor(
    colorScheme: ColorScheme,
    active: Boolean,
    onHero: Boolean
): Color = when {
    this == null && active -> colorScheme.primary.copy(alpha = 0.18f)
    this == null -> colorScheme.onSurface.copy(alpha = 0.09f)
    active -> accent.copy(alpha = 0.24f)
    onHero -> Color.White.copy(alpha = 0.14f)
    else -> controlContent.copy(alpha = 0.09f)
}

private fun PlaylistHeroVisualColors?.compactIconContentColor(
    colorScheme: ColorScheme,
    enabled: Boolean,
    active: Boolean
): Color {
    if (this == null) {
        return when {
            !enabled -> colorScheme.onSurface.copy(alpha = 0.32f)
            active -> colorScheme.primary
            else -> colorScheme.onSurfaceVariant
        }
    }
    return when {
        !enabled -> controlContent.copy(alpha = 0.32f)
        active -> readableAccent
        else -> controlContent.copy(alpha = 0.82f)
    }
}

internal fun playlistPlayLabelRes(shuffleEnabled: Boolean): Int = if (shuffleEnabled) {
    CoreCommonR.string.player_shuffle_play
} else {
    CoreCommonR.string.player_play_all
}

internal fun playlistShuffleModeLabelRes(shuffleEnabled: Boolean): Int = if (shuffleEnabled) {
    CoreCommonR.string.playlist_mode_shuffle
} else {
    CoreCommonR.string.playlist_mode_order
}

internal fun playlistRepeatModeIcon(repeatMode: Int): ImageVector =
    if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Outlined.Repeat

private fun resolvePlaylistContentColor(backgroundColor: Color): Color {
    // 再亮一点，白字的对比度就不到 3 了，深色主题里的浅粉、浅蓝都要用黑字
    return if (ColorUtils.calculateLuminance(backgroundColor.toArgb()) > 0.3) {
        Color.Black
    } else {
        Color.White
    }
}

@Composable
internal fun LocalPlaylistPlaybackActions(
    songCount: Int,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    modifier: Modifier = Modifier,
    onPlayInOrder: () -> Unit,
    onShufflePlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeatMode: () -> Unit,
    onExportToLocalPlaylist: () -> Unit,
    onEnterSelection: (() -> Unit)? = null,
    sortAction: PlaylistSortAction? = null,
    onOpenHistory: (() -> Unit)? = null
) {
    PlaylistModernPlaybackActions(
        songCount = songCount,
        shuffleEnabled = shuffleEnabled,
        repeatMode = repeatMode,
        modifier = modifier,
        onPlayInOrder = onPlayInOrder,
        onShufflePlay = onShufflePlay,
        onToggleShuffle = onToggleShuffle,
        onCycleRepeatMode = onCycleRepeatMode,
        onExportToLocalPlaylist = onExportToLocalPlaylist,
        onEnterSelection = onEnterSelection,
        sortAction = sortAction,
        onOpenHistory = onOpenHistory
    )
}

