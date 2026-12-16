package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScalePage
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlSize
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingLeadingControls
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingLeadingProgress
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingTrailingControls
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.currentNowPlayingCoverViewport
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.resolveNowPlayingCoverSize
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP

private val NowPlayingCompactLandscapeHeight = 520.dp
private val NowPlayingExpandedPlayerPaneMaxWidth = 500.dp
private val NowPlayingCompactPlayerPaneMaxWidth = 340.dp
// 紧凑横屏给顶栏 56dp、进度和控件 112dp、两段间距 8dp 和一行歌词 32dp
private val NowPlayingPhoneLandscapeFittedHeight = 208.dp
private val NowPlayingPhoneLandscapeMinimumContentHeight = 240.dp
private val NowPlayingShortPortraitHeight = 480.dp
private val NowPlayingTabletPortraitFixedContentReserve = 480.dp
private val NowPlayingTabletPortraitCoverMaxSize = 336.dp
internal val NowPlayingTabletPortraitContentMaxWidth = 560.dp
// 沉浸模式给顶栏、标题、进度、控件和工具栏预留的高度, 封面不再吃掉全部剩余空间
private val NowPlayingTabletImmersiveFixedContentReserve = 420.dp
internal val NowPlayingWideCoverMaxSize = 420.dp
// 平板横屏右侧常驻歌词栏, 非沉浸模式只需把封面收小, 与竖屏平板的普通封面同一量级
internal val NowPlayingTabletLandscapeStandardCoverMaxSize = 320.dp
private val NowPlayingTabletImmersiveMinContentWidth = 360.dp
internal val NowPlayingTabletImmersiveToolbarSpacing = 16.dp
private val NowPlayingExpandedSectionGap = 6.dp
private val NowPlayingExpandedToolbarGap = 2.dp
private val NowPlayingExpandedBottomGap = 8.dp
private const val NOW_PLAYING_EXPANDED_CONTROLS_SPACER_WEIGHT = 0.12f
private const val NOW_PLAYING_TABLET_LANDSCAPE_COVER_WIDTH_FRACTION = 0.72f
private const val NOW_PLAYING_EXPANDED_TABLET_COVER_WIDTH_FRACTION = 0.88f

internal fun shouldUseShortPortraitToolbar(compactPortrait: Boolean, windowHeight: Dp): Boolean =
    compactPortrait && windowHeight <= NowPlayingShortPortraitHeight

// 首次测量前 maxValue 为 Int.MAX_VALUE，此时不能让滚动容器抢走播放器手势
internal fun hasMeasuredPortraitOverflow(maxScrollPx: Int): Boolean =
    maxScrollPx in 1 until Int.MAX_VALUE

internal fun isNowPlayingPhoneLandscape(
    isLandscape: Boolean,
    smallestScreenWidthDp: Int
): Boolean = isLandscape && smallestScreenWidthDp < PHONE_SMALLEST_SCREEN_WIDTH_DP

internal fun isNowPlayingTabletPortrait(
    isLandscape: Boolean,
    smallestScreenWidthDp: Int
): Boolean = !isLandscape && smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP

/** 沉浸模式不显示封面歌词, 竖屏平板改走大封面布局, 不给隐藏的歌词留空位 */
internal fun shouldUseNowPlayingTabletPortraitLayout(
    tabletPortrait: Boolean,
    immersiveMode: Boolean
): Boolean = tabletPortrait && !immersiveMode

/** 平板横屏同样跟随沉浸模式: 开启保留撑满播放栏的大封面, 关闭收小封面 (#751); 手机横屏空间有限不区分 */
internal fun resolveNowPlayingWideCoverMaxSize(tabletLandscape: Boolean, immersiveMode: Boolean): Dp =
    if (tabletLandscape && !immersiveMode) NowPlayingTabletLandscapeStandardCoverMaxSize else NowPlayingWideCoverMaxSize

/** 竖屏平板沉浸模式按封面放得下的边长定内容宽度, 标题、进度和工具栏与封面两侧对齐, 剩余高度留作间距 */
internal fun resolveNowPlayingTabletImmersiveContentWidth(availableWidth: Dp, availableHeight: Dp): Dp = minOf(
    availableWidth,
    NowPlayingTabletPortraitContentMaxWidth,
    (availableHeight - NowPlayingTabletImmersiveFixedContentReserve).coerceAtLeast(NowPlayingTabletImmersiveMinContentWidth)
)

internal fun shouldUseStandaloneNowPlayingLyricsPage(
    showLyricsScreen: Boolean,
    wideLandscape: Boolean
): Boolean = showLyricsScreen && !wideLandscape

internal fun resolveNowPlayingLyricFontPage(showLyricsScreen: Boolean): LyricFontScalePage =
    if (showLyricsScreen) LyricFontScalePage.LYRICS else LyricFontScalePage.COVER

internal fun resolveNowPlayingPageControlSize(
    preferences: PlaybackControlLayoutPreferences,
    showLyricsScreen: Boolean
): PlaybackControlSize = if (showLyricsScreen) preferences.lyricsSize else preferences.nowPlayingSize

internal data class NowPlayingControlBaseSizes(
    val secondaryButtonSize: Dp,
    val primaryButtonSize: Dp,
    val spacing: Dp,
    val iconSize: Dp
)

internal fun resolveNowPlayingControlBaseSizes(
    phoneLandscape: Boolean,
    wideLandscape: Boolean,
    compactWideLayout: Boolean,
    compactPortrait: Boolean
): NowPlayingControlBaseSizes = when {
    phoneLandscape -> NowPlayingControlBaseSizes(36.dp, 44.dp, 12.dp, 20.dp)
    wideLandscape && compactWideLayout -> NowPlayingControlBaseSizes(42.dp, 52.dp, 18.dp, 24.dp)
    wideLandscape -> NowPlayingControlBaseSizes(46.dp, 56.dp, 22.dp, 24.dp)
    compactPortrait -> NowPlayingControlBaseSizes(42.dp, 52.dp, 12.dp, 24.dp)
    // 主键明显大于两侧按钮, 一眼能找到播放/暂停
    else -> NowPlayingControlBaseSizes(42.dp, 56.dp, 18.dp, 24.dp)
}

/** Glyph-to-button ratio of the primary transport key; Clean has no container so the glyph fills more */
internal fun nowPlayingPrimaryGlyphRatio(clean: Boolean): Float = if (clean) 0.72f else 0.42f

/** 缓冲圈是细线, 跟着放大的字形一起放大会显得笨重, 按主键尺寸取一个收敛的大小 */
internal fun nowPlayingWaitingIndicatorSize(primaryButtonSize: Dp): Dp =
    (primaryButtonSize * 0.36f).coerceIn(18.dp, 26.dp)

internal data class NowPlayingWideLayoutSpec(
    val compactHeight: Boolean,
    val contentHeight: Dp,
    val scrollEnabled: Boolean,
    val playerPaneWidth: Dp,
    val paneSpacing: Dp,
    val sectionSpacing: Dp,
    val coverVerticalPadding: Dp,
    val progressVerticalOffset: Dp,
    val controlAreaVerticalOffset: Dp
)

internal fun resolveNowPlayingWideLayoutSpec(
    availableWidth: Dp,
    availableHeight: Dp,
    phoneLandscape: Boolean = false,
    fontScale: Float = 1f
): NowPlayingWideLayoutSpec {
    val compactHeight = phoneLandscape || availableHeight < NowPlayingCompactLandscapeHeight
    val contentHeight = nowPlayingWideContentHeight(availableHeight, phoneLandscape, fontScale)
    val controlAreaOffset = nowPlayingWideControlAreaOffset(phoneLandscape, compactHeight)
    return NowPlayingWideLayoutSpec(
        compactHeight = compactHeight,
        contentHeight = contentHeight,
        scrollEnabled = contentHeight > availableHeight,
        playerPaneWidth = if (compactHeight) {
            minOf(availableWidth * 0.40f, NowPlayingCompactPlayerPaneMaxWidth)
        } else {
            minOf(availableWidth * 0.44f, NowPlayingExpandedPlayerPaneMaxWidth)
        },
        paneSpacing = if (compactHeight) 16.dp else 40.dp,
        sectionSpacing = if (compactHeight) 4.dp else 16.dp,
        coverVerticalPadding = 8.dp,
        progressVerticalOffset = if (compactHeight) controlAreaOffset * 2 else (-24).dp,
        controlAreaVerticalOffset = controlAreaOffset
    )
}

private fun nowPlayingWideContentHeight(availableHeight: Dp, phoneLandscape: Boolean, fontScale: Float): Dp {
    if (!phoneLandscape) return availableHeight
    // 默认字号下，标题和底栏之间还能放下一行歌词时，不让滚动容器把播放键推到屏外
    val minimum = if (fontScale > 1f) {
        NowPlayingPhoneLandscapeMinimumContentHeight
    } else {
        NowPlayingPhoneLandscapeFittedHeight
    }
    return if (availableHeight >= minimum) availableHeight else NowPlayingPhoneLandscapeMinimumContentHeight
}

private fun nowPlayingWideControlAreaOffset(phoneLandscape: Boolean, compactHeight: Boolean): Dp = when {
    phoneLandscape -> 0.dp
    compactHeight -> (-4).dp
    else -> (-20).dp
}

internal enum class NowPlayingWideControlSlot { PROGRESS, CONTROLS }

internal data class NowPlayingWideControlPlacement(
    val leading: List<NowPlayingWideControlSlot>,
    val trailing: List<NowPlayingWideControlSlot>
)

internal fun resolveNowPlayingWideControlPlacement(
    controlsAtBottom: Boolean,
    progressAtBottom: Boolean,
    compactHeight: Boolean = false
): NowPlayingWideControlPlacement = NowPlayingWideControlPlacement(
    leading = buildList {
        if (!progressAtBottom) add(NowPlayingWideControlSlot.PROGRESS)
        if (!controlsAtBottom) add(NowPlayingWideControlSlot.CONTROLS)
    },
    trailing = buildList {
        if (!compactHeight || controlsAtBottom) {
            if (progressAtBottom) add(NowPlayingWideControlSlot.PROGRESS)
            if (controlsAtBottom) add(NowPlayingWideControlSlot.CONTROLS)
        }
    }
)

internal data class NowPlayingWideControlOffsets(
    val identity: Dp,
    val progress: Dp,
    val controls: Dp,
    val toolbar: Dp
)

internal fun resolveNowPlayingWideControlOffsets(
    spec: NowPlayingWideLayoutSpec,
    placement: NowPlayingWideControlPlacement
): NowPlayingWideControlOffsets {
    // 宽松横屏把信息和其下控件一起抬高，短横屏顶部没有同样的留白
    val leadingOffset = if (spec.compactHeight) 0.dp else spec.controlAreaVerticalOffset
    val controlsAdjustment = if (spec.compactHeight) 0.dp else 8.dp
    return NowPlayingWideControlOffsets(
        identity = leadingOffset,
        progress = if (NowPlayingWideControlSlot.PROGRESS in placement.trailing) {
            spec.progressVerticalOffset
        } else {
            spec.progressVerticalOffset - spec.controlAreaVerticalOffset + leadingOffset
        },
        controls = (if (NowPlayingWideControlSlot.CONTROLS in placement.trailing) {
            spec.controlAreaVerticalOffset
        } else {
            leadingOffset
        }) + controlsAdjustment,
        toolbar = spec.controlAreaVerticalOffset
    )
}

internal data class NowPlayingWideLyricViewport(
    val offset: Dp,
    val topFadeLength: Dp,
    val bottomFadeLength: Dp
)

internal fun resolveNowPlayingWideLyricViewport(availableHeight: Dp): NowPlayingWideLyricViewport =
    NowPlayingWideLyricViewport(
        offset = minOf(availableHeight * 0.18f, 72.dp),
        topFadeLength = minOf(availableHeight * 0.20f, 132.dp),
        bottomFadeLength = minOf(availableHeight * 0.28f, 220.dp)
    )

internal data class NowPlayingTabletPortraitLayoutSpec(
    val contentWidth: Dp,
    val coverSize: Dp,
    val controlsWidth: Dp,
    val toolbarWidth: Dp
)

internal fun resolveNowPlayingTabletPortraitLayoutSpec(
    availableWidth: Dp,
    availableHeight: Dp
): NowPlayingTabletPortraitLayoutSpec {
    val contentWidth = minOf(availableWidth, NowPlayingTabletPortraitContentMaxWidth)
    // 短竖屏优先为控件和歌词留空间，封面只占预留后高度的一半
    val coverHeightBudget = (availableHeight - NowPlayingTabletPortraitFixedContentReserve)
        .coerceAtLeast(0.dp) * 0.5f
    return NowPlayingTabletPortraitLayoutSpec(
        contentWidth = contentWidth,
        coverSize = minOf(
            contentWidth * 0.66f, availableHeight * 0.30f,
            NowPlayingTabletPortraitCoverMaxSize, coverHeightBudget
        ),
        controlsWidth = minOf(contentWidth, 440.dp),
        toolbarWidth = minOf(contentWidth, 400.dp)
    )
}

@Composable
internal fun NowPlayingTabletPortraitLayout(
    controlsAtBottom: Boolean,
    progressAtBottom: Boolean,
    lyricsVisible: Boolean,
    topBar: @Composable () -> Unit,
    cover: @Composable (Modifier, Dp) -> Unit,
    identity: @Composable () -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable () -> Unit,
    lyrics: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    fold: NowPlayingTabletopFold? = rememberNowPlayingTabletopFold(NowPlayingPortraitContentVerticalPadding)
) {
    BoxWithConstraints(
        modifier = modifier.testTag("nowPlayingTabletPortraitLayout"),
        contentAlignment = Alignment.TopCenter
    ) {
        if (fold?.splits(maxHeight) == true) {
            NowPlayingTabletopLayout(
                fold, topBar, { cover(it, NowPlayingTabletPortraitCoverMaxSize) },
                identity, progress, controls, toolbar, lyrics.takeIf { lyricsVisible }
            )
            return@BoxWithConstraints
        }
        val spec = resolveNowPlayingTabletPortraitLayoutSpec(maxWidth, maxHeight)
        val centeredProgress: @Composable () -> Unit = {
            Box(Modifier.width(spec.controlsWidth)) { progress() }
        }
        val centeredControls: @Composable () -> Unit = {
            Box(Modifier.width(spec.controlsWidth), contentAlignment = Alignment.Center) { controls() }
        }
        Column(
            modifier = Modifier.width(spec.contentWidth).fillMaxHeight()
                .testTag("nowPlayingTabletPortraitContent"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            topBar()
            Spacer(Modifier.height(12.dp))
            cover(Modifier.fillMaxWidth().height(spec.coverSize), spec.coverSize)
            Spacer(Modifier.height(16.dp))
            identity()
            NowPlayingLeadingProgress(progressAtBottom, false, centeredProgress)
            NowPlayingLeadingControls(controlsAtBottom, centeredControls)
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 12.dp)
                    .testTag("nowPlayingTabletPortraitLyrics")
            ) {
                if (lyricsVisible) lyrics()
            }
            NowPlayingTrailingControls(
                controlsAtBottom, progressAtBottom, false, centeredProgress, centeredControls
            )
            Box(Modifier.width(spec.toolbarWidth)) { toolbar() }
        }
    }
}

@Composable
internal fun NowPlayingWideLayout(
    controlsAtBottom: Boolean,
    progressAtBottom: Boolean,
    topBar: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    identity: @Composable (Boolean) -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable (Boolean) -> Unit,
    lyrics: @Composable (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    phoneLandscape: Boolean,
    phoneTopActions: @Composable () -> Unit,
    fold: NowPlayingTabletopFold? = rememberNowPlayingTabletopFold(NowPlayingLandscapeContentVerticalPadding)
) {
    BoxWithConstraints(modifier.testTag("nowPlayingWideLayout")) {
        val spec = resolveNowPlayingWideLayoutSpec(maxWidth, maxHeight, phoneLandscape, LocalDensity.current.fontScale)
        if (phoneLandscape) {
            NowPlayingPhoneLandscape(
                spec, topBar, cover, identity, phoneTopActions,
                progress, controls, toolbar, lyrics
            )
        } else if (fold?.splits(maxHeight) == true) {
            NowPlayingTabletopLayout(
                fold, topBar, cover, { identity(false) }, progress, controls,
                toolbar = { toolbar(false) },
                lyrics = { lyrics(true) }
            )
        } else {
            NowPlayingTabletLandscape(
                spec, controlsAtBottom, progressAtBottom, topBar, cover,
                identity, progress, controls, toolbar, lyrics
            )
        }
    }
}

@Composable
private fun NowPlayingTabletLandscape(
    spec: NowPlayingWideLayoutSpec,
    controlsAtBottom: Boolean,
    progressAtBottom: Boolean,
    topBar: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    identity: @Composable (Boolean) -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable (Boolean) -> Unit,
    lyrics: @Composable (Boolean) -> Unit
) {
    val placement = resolveNowPlayingWideControlPlacement(
        controlsAtBottom, progressAtBottom, spec.compactHeight
    )
    val offsets = resolveNowPlayingWideControlOffsets(spec, placement)
    val tabletIdentity: @Composable (Boolean) -> Unit = { compact ->
        Box(Modifier.offset(y = offsets.identity)) { identity(compact) }
    }
    val tabletProgress: @Composable () -> Unit = {
        // 利用上方已有空白抬高进度区，不挤占封面和歌词的测量高度
        Box(Modifier.offset(y = offsets.progress)) { progress() }
    }
    val tabletControls: @Composable () -> Unit = {
        Box(Modifier.offset(y = offsets.controls)) { controls() }
    }
    val tabletToolbar: @Composable (Boolean) -> Unit = { compact ->
        Box(Modifier.offset(y = offsets.toolbar)) { toolbar(compact) }
    }
    if (spec.compactHeight) {
        NowPlayingCompactLandscape(
            spec, placement, topBar, cover, tabletIdentity, tabletProgress, tabletControls, tabletToolbar, lyrics
        )
    } else {
        // 宽松横屏按紧凑间距顺排, 不再用偏移挪位置
        NowPlayingExpandedLandscape(
            spec, placement, topBar, cover, identity, progress, controls, toolbar, lyrics
        )
    }
}

@Composable
private fun NowPlayingExpandedLandscape(
    spec: NowPlayingWideLayoutSpec,
    placement: NowPlayingWideControlPlacement,
    topBar: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    identity: @Composable (Boolean) -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable (Boolean) -> Unit,
    lyrics: @Composable (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(spec.paneSpacing)
    ) {
        Column(
            modifier = Modifier.width(spec.playerPaneWidth).fillMaxHeight()
                .testTag("nowPlayingPlayerPane"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            topBar()
            // 两侧等宽内边距限宽, 只在封面盒内居中一次, 避免两次取整让左右留白差出像素
            cover(
                Modifier.fillMaxWidth()
                    .padding(
                        horizontal = spec.playerPaneWidth *
                            ((1f - NOW_PLAYING_EXPANDED_TABLET_COVER_WIDTH_FRACTION) / 2f),
                        vertical = spec.coverVerticalPadding
                    )
                    .weight(1f)
            )
            // 封面吃掉剩余高度, 下方固定为歌名, 进度, 播放键, 工具栏的紧凑顺序;
            // 封面权重已把这组控件压到底部, 置底偏好在这里不再需要额外空白
            // 封面自带上下留白, 进度下方的音频信息行也自带高度, 这两处不再叠加间距
            identity(false)
            Spacer(Modifier.height(NowPlayingExpandedSectionGap))
            progress()
            Spacer(Modifier.height(NowPlayingExpandedSectionGap))
            controls()
            Spacer(Modifier.height(NowPlayingExpandedToolbarGap))
            toolbar(false)
            Spacer(Modifier.height(NowPlayingExpandedBottomGap))
        }
        NowPlayingWideLyricPane(
            compactHeight = false,
            lyrics = lyrics,
            modifier = Modifier.weight(1f).fillMaxHeight()
        )
    }
}

@Composable
private fun NowPlayingWideControlSection(
    slots: List<NowPlayingWideControlSlot>,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit
) {
    slots.forEach { slot -> NowPlayingWideControl(slot, progress, controls) }
}

@Composable
private fun NowPlayingWideControl(
    slot: NowPlayingWideControlSlot,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit
) {
    if (slot == NowPlayingWideControlSlot.PROGRESS) progress() else controls()
}

@Composable
private fun NowPlayingPhoneLandscape(
    spec: NowPlayingWideLayoutSpec,
    backBar: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    identity: @Composable (Boolean) -> Unit,
    topActions: @Composable () -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable (Boolean) -> Unit,
    lyrics: @Composable (Boolean) -> Unit
) {
    // 极短横屏保留封面和操作入口的空间，内容可滚动到完整底栏
    val scrollState = rememberScrollState()
    val viewportModifier = Modifier.fillMaxSize().verticalScroll(scrollState, enabled = spec.scrollEnabled)
    Column(viewportModifier) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .height(spec.contentHeight),
            horizontalArrangement = Arrangement.spacedBy(spec.paneSpacing)
        ) {
            Column(
                modifier = Modifier.width(spec.playerPaneWidth).fillMaxHeight()
                    .testTag("nowPlayingPlayerPane"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                backBar()
                cover(Modifier.fillMaxWidth().weight(1f).padding(vertical = spec.coverVerticalPadding))
                Box(Modifier.fillMaxWidth().testTag("nowPlayingPhoneAuxiliaryActions")) { toolbar(true) }
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("nowPlayingDetailsPane"),
                horizontalAlignment = Alignment.Start
            ) {
                Row(
                    // 预排到可视区外的歌词行不能遮住标题栏按钮的无障碍区域
                    modifier = Modifier.fillMaxWidth().zIndex(1f).testTag("nowPlayingPhoneHeader"),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(Modifier.weight(1f).padding(end = 8.dp)) { identity(true) }
                    Box(Modifier.testTag("nowPlayingTopActions")) { topActions() }
                }
                Spacer(Modifier.height(spec.sectionSpacing))
                NowPlayingWideLyricPane(
                    compactHeight = true,
                    lyrics = lyrics,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
                Spacer(Modifier.height(spec.sectionSpacing))
                Column(
                    modifier = Modifier.fillMaxWidth().testTag("nowPlayingBottomControls"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    progress()
                    controls()
                }
            }
        }
    }
}

@Composable
private fun NowPlayingCompactLandscape(
    spec: NowPlayingWideLayoutSpec,
    placement: NowPlayingWideControlPlacement,
    topBar: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    identity: @Composable (Boolean) -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable (Boolean) -> Unit,
    lyrics: @Composable (Boolean) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(spec.paneSpacing)
        ) {
            Column(
                modifier = Modifier.width(spec.playerPaneWidth).fillMaxHeight()
                    .testTag("nowPlayingPlayerPane"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                topBar()
                cover(
                    Modifier.width(spec.playerPaneWidth * NOW_PLAYING_TABLET_LANDSCAPE_COVER_WIDTH_FRACTION)
                        .weight(1f).padding(vertical = spec.coverVerticalPadding)
                )
                toolbar(true)
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.Start
            ) {
                identity(true)
                Spacer(Modifier.height(spec.sectionSpacing))
                NowPlayingWideControlSection(placement.leading, progress, controls)
                NowPlayingWideLyricPane(
                    compactHeight = true,
                    lyrics = lyrics,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
            }
        }
        if (placement.trailing.isEmpty()) return@Column
        Spacer(Modifier.height(spec.sectionSpacing))
        NowPlayingCompactControlFooter(spec, placement.trailing, progress, controls)
    }
}

@Composable
private fun NowPlayingCompactControlFooter(
    spec: NowPlayingWideLayoutSpec,
    slots: List<NowPlayingWideControlSlot>,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("nowPlayingBottomControls"),
        horizontalArrangement = Arrangement.spacedBy(spec.paneSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        slots.forEach { slot ->
            // 双区底栏沿用上方分栏，单区底栏仍使用整行
            val slotModifier = if (slots.size > 1 && slot == NowPlayingWideControlSlot.PROGRESS) {
                Modifier.width(spec.playerPaneWidth)
            } else {
                Modifier.weight(1f)
            }
            Box(slotModifier, contentAlignment = Alignment.Center) {
                NowPlayingWideControl(slot, progress, controls)
            }
        }
    }
}

@Composable
private fun NowPlayingWideLyricPane(
    compactHeight: Boolean,
    lyrics: @Composable (Boolean) -> Unit,
    modifier: Modifier
) {
    Box(modifier = modifier.testTag("nowPlayingLyricPane")) {
        Box(Modifier.fillMaxSize().padding(horizontal = if (compactHeight) 8.dp else 20.dp)) {
            lyrics(compactHeight)
        }
    }
}

// 普通竖屏为歌词保留中间区域，紧凑和沉浸模式把这部分高度让给封面
@Composable
internal fun NowPlayingPortraitLayout(
    modifier: Modifier,
    beforeCoverSpacing: Dp,
    topBar: @Composable () -> Unit,
    cover: @Composable () -> Unit,
    leadingContent: @Composable ColumnScope.() -> Unit,
    middleContent: (@Composable ColumnScope.() -> Unit)? = null,
    trailingContent: @Composable ColumnScope.() -> Unit,
    fold: NowPlayingTabletopFold? = rememberNowPlayingTabletopFold(NowPlayingPortraitContentVerticalPadding)
) {
    val viewport = currentNowPlayingCoverViewport()
    val fillCover = middleContent == null
    val scroll = rememberScrollState()
    Layout(
        modifier = modifier
            .testTag(if (fillCover) "nowPlayingImmersivePortraitLayout" else "nowPlayingPhonePortraitLayout")
            .fillMaxSize()
            .verticalScroll(scroll, enabled = hasMeasuredPortraitOverflow(scroll.maxValue)),
        content = {
            Box { topBar() }
            Box(Modifier.testTag(if (fillCover) "nowPlayingImmersiveCover" else "nowPlayingPhonePortraitCover")) {
                cover()
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, content = leadingContent)
            Column(horizontalAlignment = Alignment.CenterHorizontally) { middleContent?.invoke(this) }
            Column(horizontalAlignment = Alignment.CenterHorizontally, content = trailingContent)
        }
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val childConstraints = Constraints(maxWidth = width)
        val (topBarMeasurable, coverMeasurable, leadingMeasurable, middleMeasurable, trailingMeasurable) =
            measurables
        val topBarPlaceable = topBarMeasurable.measure(childConstraints)
        val leadingPlaceable = leadingMeasurable.measure(childConstraints)
        val trailingPlaceable = trailingMeasurable.measure(childConstraints)
        // fillMaxSize 在滚动容器外固定视窗下限，控件本身也放不下时才需要滚动
        val fixedHeight = topBarPlaceable.height + leadingPlaceable.height + trailingPlaceable.height
        val height = maxOf(constraints.minHeight, fixedHeight)
        val spacing = minOf(beforeCoverSpacing.roundToPx(), height - fixedHeight)
        val coverTop = topBarPlaceable.height + spacing
        val coverBudget = height - fixedHeight - spacing
        val controlsHeight = leadingPlaceable.height + trailingPlaceable.height
        val tabletop = fold?.takeIf { it.splits(height.toDp(), coverTop.toDp(), controlsHeight.toDp()) }
        val upperCoverSpace = tabletop?.let { it.upperHeight.roundToPx() - coverTop }
        val maxCoverHeight = if (fillCover) coverBudget else {
            val preferredSize = resolveNowPlayingCoverSize(
                viewport.wideLandscape, viewport.landscape, viewport.windowWidth,
                width.toDp(), (height - coverTop).toDp()
            )
            minOf(preferredSize.roundToPx(), coverBudget)
        }
        val coverPlaceable = coverMeasurable.measure(
            childConstraints.copy(maxHeight = minOf(maxCoverHeight, upperCoverSpace ?: maxCoverHeight))
        )
        // 半折叠时封面在上半屏居中, 歌名和控件整组从折痕下方开始
        val coverInset = upperCoverSpace?.let { (it - coverPlaceable.height) / 2 } ?: 0
        val leadingTop = tabletop?.lowerTop?.roundToPx() ?: (coverTop + coverPlaceable.height)
        // 歌词和置底留白共享剩余高度, 和原来 Column 的权重分配一致
        val middleHeight = (height - leadingTop - controlsHeight).coerceAtLeast(0)
        val middlePlaceable = middleMeasurable.measure(
            Constraints(maxWidth = width, minHeight = middleHeight, maxHeight = middleHeight)
        )
        layout(width, height) {
            fun centerX(placeableWidth: Int) =
                Alignment.CenterHorizontally.align(placeableWidth, width, layoutDirection)
            topBarPlaceable.place(centerX(topBarPlaceable.width), 0)
            coverPlaceable.place(centerX(coverPlaceable.width), coverTop + coverInset)
            leadingPlaceable.place(centerX(leadingPlaceable.width), leadingTop)
            middlePlaceable.place(centerX(middlePlaceable.width), leadingTop + leadingPlaceable.height)
            trailingPlaceable.place(centerX(trailingPlaceable.width), height - trailingPlaceable.height)
        }
    }
}
