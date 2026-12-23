package moe.ouom.neriplayer.ui.screen

import android.content.res.Configuration
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScalePage
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlSize
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingControlPlacement
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.nowPlayingBackIcon
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.resolveNowPlayingAdaptiveCoverSize
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.resolveNowPlayingTopBarButtonSize
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.resolveNowPlayingPhoneTopActionButtonSize
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletPortraitContentMaxWidth
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletImmersiveContentWidth
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletLandscapeStandardCoverMaxSize
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingWideCoverMaxSize
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingWideCoverMaxSize
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingWideLayoutSpec
import moe.ouom.neriplayer.ui.screen.nowplaying.shouldUseNowPlayingTabletPortraitLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingWideControlSlot
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingWideControlPlacement
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingWideControlOffsets
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingWideLyricViewport
import moe.ouom.neriplayer.ui.screen.nowplaying.isNowPlayingLandscape
import moe.ouom.neriplayer.ui.screen.nowplaying.isNowPlayingPhoneLandscape
import moe.ouom.neriplayer.ui.screen.nowplaying.hasMeasuredPortraitOverflow
import moe.ouom.neriplayer.ui.screen.nowplaying.isNowPlayingTabletPortrait
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletPortraitLayoutSpec
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingControlBaseSizes
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingLyricFontPage
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingPageControlSize
import moe.ouom.neriplayer.ui.screen.nowplaying.shouldUseStandaloneNowPlayingLyricsPage
import moe.ouom.neriplayer.ui.screen.nowplaying.shouldUseShortPortraitToolbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingAdaptiveLayoutTest {
    @Test
    fun `portrait keeps gestures until measured content exceeds the viewport`() {
        assertFalse(hasMeasuredPortraitOverflow(Int.MAX_VALUE))
        assertFalse(hasMeasuredPortraitOverflow(0))
        assertTrue(hasMeasuredPortraitOverflow(1))
    }

    @Test
    fun `only short compact portrait windows remove the extra toolbar spacing`() {
        assertTrue(shouldUseShortPortraitToolbar(true, 400.dp))
        assertTrue(shouldUseShortPortraitToolbar(true, 480.dp))
        assertFalse(shouldUseShortPortraitToolbar(true, 481.dp))
        assertFalse(shouldUseShortPortraitToolbar(false, 400.dp))
    }

    @Test
    fun `only short phone landscape grows a scrollable viewport while normal windows keep exit gestures`() {
        val shortPhone = resolveNowPlayingWideLayoutSpec(560.dp, 180.dp, phoneLandscape = true)
        assertEquals(240.dp, shortPhone.contentHeight)
        assertTrue(shortPhone.scrollEnabled)
        listOf(240.dp, 360.dp).forEach { height ->
            val phone = resolveNowPlayingWideLayoutSpec(840.dp, height, phoneLandscape = true)
            assertEquals(height, phone.contentHeight)
            assertFalse(phone.scrollEnabled)
        }
        val tablet = resolveNowPlayingWideLayoutSpec(600.dp, 180.dp)
        assertEquals(180.dp, tablet.contentHeight)
        assertFalse(tablet.scrollEnabled)
    }

    @Test
    fun `phone landscape fits the remaining height after system bars and player padding`() {
        for (height in listOf(208.dp, 216.dp, 239.dp)) {
            val phone = resolveNowPlayingWideLayoutSpec(528.dp, height, phoneLandscape = true)
            assertEquals(height, phone.contentHeight)
            assertFalse(phone.scrollEnabled)
        }
    }

    @Test
    fun `phone landscape preserves the scroll range for large text and shorter windows`() {
        val large = resolveNowPlayingWideLayoutSpec(528.dp, 216.dp, phoneLandscape = true, fontScale = 1.5f)
        val short = resolveNowPlayingWideLayoutSpec(528.dp, 207.dp, phoneLandscape = true)
        for (spec in listOf(large, short)) {
            assertEquals(240.dp, spec.contentHeight)
            assertTrue(spec.scrollEnabled)
        }
    }

    @Test
    fun `expanded player balances section gaps while short landscape preserves its top gap`() {
        listOf(800.dp, 480.dp).forEach { height ->
            val spec = resolveNowPlayingWideLayoutSpec(1280.dp, height)
            val progressOffsetFromIdentity = (-4).dp
            val leadingOffset = if (spec.compactHeight) 0.dp else (-20).dp
            NowPlayingControlPlacement.entries.forEach { placement ->
                val sections = resolveNowPlayingWideControlPlacement(
                    placement.placesControlsAtBottom, placement.placesProgressAtBottom, spec.compactHeight
                )
                val offsets = resolveNowPlayingWideControlOffsets(spec, sections)
                if (placement == NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS) {
                    assertEquals(spec.progressVerticalOffset, offsets.progress)
                    assertEquals(if (spec.compactHeight) (-4).dp else (-12).dp, offsets.controls)
                    assertEquals(if (spec.compactHeight) 4.dp else 12.dp, offsets.controls - offsets.progress)
                } else {
                    assertEquals(progressOffsetFromIdentity + leadingOffset, offsets.progress)
                    assertEquals(
                        if (spec.compactHeight) 0.dp else 12.dp,
                        spec.sectionSpacing + offsets.progress - offsets.identity
                    )
                    assertEquals(
                        if (!spec.compactHeight) (-12).dp
                        else if (placement == NowPlayingControlPlacement.BOTTOM) spec.controlAreaVerticalOffset
                        else leadingOffset,
                        offsets.controls
                    )
                }
                assertEquals(leadingOffset, offsets.identity)
                if (spec.compactHeight) {
                    assertEquals(4.dp, spec.sectionSpacing + offsets.identity)
                } else {
                    assertEquals(8.dp, spec.coverVerticalPadding + 20.dp + offsets.identity)
                }
                assertEquals(spec.controlAreaVerticalOffset, offsets.toolbar)
            }
        }
        val phoneSpec = resolveNowPlayingWideLayoutSpec(840.dp, 360.dp, phoneLandscape = true)
        val phoneOffsets = resolveNowPlayingWideControlOffsets(
            phoneSpec, resolveNowPlayingWideControlPlacement(true, true)
        )
        assertEquals(0.dp, phoneOffsets.identity)
        assertEquals(0.dp, phoneOffsets.progress)
        assertEquals(0.dp, phoneOffsets.controls)
        assertEquals(0.dp, phoneOffsets.toolbar)
    }

    @Test
    fun `tablet landscape lifts progress within the existing gap and phone retains its footer`() {
        val tablet = resolveNowPlayingWideLayoutSpec(1280.dp, 800.dp)
        val shortTablet = resolveNowPlayingWideLayoutSpec(1280.dp, 480.dp)
        val phone = resolveNowPlayingWideLayoutSpec(840.dp, 360.dp, phoneLandscape = true)
        assertEquals((-24).dp, tablet.progressVerticalOffset)
        assertEquals((-8).dp, shortTablet.progressVerticalOffset)
        assertEquals(0.dp, phone.progressVerticalOffset)
        assertEquals((-20).dp, tablet.controlAreaVerticalOffset)
        assertEquals((-4).dp, shortTablet.controlAreaVerticalOffset)
        assertEquals(0.dp, phone.controlAreaVerticalOffset)
        listOf(tablet, shortTablet).forEach { spec ->
            assertTrue(spec.controlAreaVerticalOffset - spec.progressVerticalOffset <= spec.sectionSpacing)
            assertTrue(-spec.controlAreaVerticalOffset <= spec.sectionSpacing + spec.coverVerticalPadding)
        }
    }

    @Test
    fun `expanded and short tablet keep each persisted placement in the same order`() {
        val progress = NowPlayingWideControlSlot.PROGRESS
        val controls = NowPlayingWideControlSlot.CONTROLS
        val expected = mapOf(
            NowPlayingControlPlacement.LOWER to (listOf(progress, controls) to emptyList()),
            NowPlayingControlPlacement.BOTTOM to (listOf(progress) to listOf(controls)),
            NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS to (emptyList<NowPlayingWideControlSlot>() to listOf(progress, controls))
        )
        listOf(false, true).forEach { compactHeight ->
            expected.forEach { (placement, sections) ->
                val resolved = resolveNowPlayingWideControlPlacement(
                    placement.placesControlsAtBottom, placement.placesProgressAtBottom, compactHeight
                )
                assertEquals(sections.first, resolved.leading)
                assertEquals(sections.second, resolved.trailing)
                assertEquals(listOf(progress, controls), resolved.leading + resolved.trailing)
            }
        }
    }

    @Test
    fun `independent progress flags retain the legacy expanded and compact behavior`() {
        val expanded = resolveNowPlayingWideControlPlacement(false, true)
        val compact = resolveNowPlayingWideControlPlacement(false, true, compactHeight = true)
        assertEquals(listOf(NowPlayingWideControlSlot.CONTROLS), expanded.leading)
        assertEquals(listOf(NowPlayingWideControlSlot.PROGRESS), expanded.trailing)
        assertEquals(expanded.leading, compact.leading)
        assertTrue(compact.trailing.isEmpty())
    }

    @Test
    fun `tablet portrait specialization does not change phone or tablet landscape`() {
        assertTrue(isNowPlayingTabletPortrait(isLandscape = false, smallestScreenWidthDp = 600))
        assertTrue(isNowPlayingTabletPortrait(isLandscape = false, smallestScreenWidthDp = 800))
        assertFalse(isNowPlayingTabletPortrait(isLandscape = false, smallestScreenWidthDp = 360))
        assertFalse(isNowPlayingTabletPortrait(isLandscape = true, smallestScreenWidthDp = 800))
    }

    @Test
    fun `immersive tablet portrait leaves the lyrics layout for the large cover`() {
        assertTrue(shouldUseNowPlayingTabletPortraitLayout(tabletPortrait = true, immersiveMode = false))
        assertFalse(shouldUseNowPlayingTabletPortraitLayout(tabletPortrait = true, immersiveMode = true))
        assertFalse(shouldUseNowPlayingTabletPortraitLayout(tabletPortrait = false, immersiveMode = false))
        assertEquals(
            NowPlayingTabletPortraitContentMaxWidth,
            resolveNowPlayingTabletPortraitLayoutSpec(1_000.dp, 1_400.dp).contentWidth
        )
    }

    @Test
    fun `tablet landscape cover follows the immersive mode toggle`() {
        // #751: 平板横屏关闭沉浸模式后封面要明显变小, 开启时保留大封面
        assertEquals(
            NowPlayingTabletLandscapeStandardCoverMaxSize,
            resolveNowPlayingWideCoverMaxSize(tabletLandscape = true, immersiveMode = false)
        )
        assertEquals(NowPlayingWideCoverMaxSize, resolveNowPlayingWideCoverMaxSize(tabletLandscape = true, immersiveMode = true))
        assertTrue(NowPlayingTabletLandscapeStandardCoverMaxSize < NowPlayingWideCoverMaxSize)
        // 手机横屏不受沉浸模式影响
        listOf(false, true).forEach { immersive ->
            assertEquals(NowPlayingWideCoverMaxSize, resolveNowPlayingWideCoverMaxSize(tabletLandscape = false, immersiveMode = immersive))
        }
    }

    @Test
    fun `immersive tablet portrait sizes content by the cover and leaves breathing room`() {
        // 矮一些的平板按高度收窄, 封面不再吃掉全部高度
        assertEquals(458.dp, resolveNowPlayingTabletImmersiveContentWidth(600.dp, 878.dp))
        assertEquals(NowPlayingTabletPortraitContentMaxWidth, resolveNowPlayingTabletImmersiveContentWidth(800.dp, 1_200.dp))
        // 控件和工具栏至少保留手机宽度
        assertEquals(360.dp, resolveNowPlayingTabletImmersiveContentWidth(600.dp, 700.dp))
        assertEquals(340.dp, resolveNowPlayingTabletImmersiveContentWidth(340.dp, 700.dp))
    }

    @Test
    fun `tablet portrait limits cover and action widths while reserving height for lyrics`() {
        val tablet = resolveNowPlayingTabletPortraitLayoutSpec(800.dp, 1280.dp)
        assertEquals(560.dp, tablet.contentWidth)
        assertEquals(336.dp, tablet.coverSize)
        assertEquals(440.dp, tablet.controlsWidth)
        assertEquals(400.dp, tablet.toolbarWidth)
        val smallTablet = resolveNowPlayingTabletPortraitLayoutSpec(600.dp, 960.dp)
        assertEquals(240.dp, smallTablet.coverSize)
        val scaledTablet = resolveNowPlayingTabletPortraitLayoutSpec(400.dp, 640.dp)
        assertEquals(400.dp, scaledTablet.contentWidth)
        assertEquals(80.dp, scaledTablet.coverSize)
        assertTrue(scaledTablet.coverSize <= 640.dp * 0.30f)
        assertTrue(scaledTablet.controlsWidth <= scaledTablet.contentWidth)
        assertTrue(scaledTablet.toolbarWidth <= scaledTablet.contentWidth)
        assertEquals(0.dp, resolveNowPlayingTabletPortraitLayoutSpec(400.dp, 400.dp).coverSize)
    }

    @Test
    fun `both landscape page states use the shared player layout while portrait keeps the lyrics page`() {
        assertFalse(shouldUseStandaloneNowPlayingLyricsPage(showLyricsScreen = false, wideLandscape = true))
        assertFalse(shouldUseStandaloneNowPlayingLyricsPage(showLyricsScreen = true, wideLandscape = true))
        assertFalse(shouldUseStandaloneNowPlayingLyricsPage(showLyricsScreen = false, wideLandscape = false))
        assertTrue(shouldUseStandaloneNowPlayingLyricsPage(showLyricsScreen = true, wideLandscape = false))
    }

    @Test
    fun `landscape page states retain independent lyric fonts and control preferences`() {
        val scales = LyricFontScales(0.9f, 1.1f, 1.3f, 1.5f)
        val coverPage = resolveNowPlayingLyricFontPage(showLyricsScreen = false)
        val lyricsPage = resolveNowPlayingLyricFontPage(showLyricsScreen = true)
        assertEquals(LyricFontScalePage.COVER, coverPage)
        assertEquals(LyricFontScalePage.LYRICS, lyricsPage)
        assertEquals(0.9f, scales.scaleFor(scales.lyricTargetFor(coverPage)), 0f)
        assertEquals(1.1f, scales.scaleFor(scales.translationTargetFor(coverPage)), 0f)
        assertEquals(1.3f, scales.scaleFor(scales.lyricTargetFor(lyricsPage)), 0f)
        assertEquals(1.5f, scales.scaleFor(scales.translationTargetFor(lyricsPage)), 0f)
        val preferences = PlaybackControlLayoutPreferences(
            nowPlayingSize = PlaybackControlSize.SMALL,
            lyricsSize = PlaybackControlSize.LARGE
        )
        assertEquals(PlaybackControlSize.SMALL, resolveNowPlayingPageControlSize(preferences, showLyricsScreen = false))
        assertEquals(PlaybackControlSize.LARGE, resolveNowPlayingPageControlSize(preferences, showLyricsScreen = true))
    }

    @Test
    fun `wide phone uses height constrained layout even with a tablet width`() {
        assertTrue(resolveNowPlayingWideLayoutSpec(840.dp, 360.dp).compactHeight)
        assertTrue(resolveNowPlayingWideLayoutSpec(1280.dp, 480.dp).compactHeight)
        assertFalse(resolveNowPlayingWideLayoutSpec(1280.dp, 800.dp).compactHeight)
    }

    @Test
    fun `expanded tablet keeps controls together and gives lyrics the wider pane`() {
        val spec = resolveNowPlayingWideLayoutSpec(1280.dp, 800.dp)
        val lyricsWidth = 1280.dp - spec.playerPaneWidth - spec.paneSpacing
        assertTrue(spec.playerPaneWidth <= 500.dp)
        assertTrue(lyricsWidth > spec.playerPaneWidth)
    }

    @Test
    fun `cover yields to controls instead of measuring against the full screen`() {
        assertEquals(160.dp, resolveNowPlayingAdaptiveCoverSize(320.dp, 160.dp, 420.dp))
        assertEquals(320.dp, resolveNowPlayingAdaptiveCoverSize(320.dp, 600.dp, 420.dp))
        assertEquals(420.dp, resolveNowPlayingAdaptiveCoverSize(600.dp, 600.dp, 420.dp))
        assertEquals(0.dp, resolveNowPlayingAdaptiveCoverSize(320.dp, 0.dp, 420.dp))
    }

    @Test
    fun `phone lyric fades leave a visible central area in a short pane`() {
        val viewport = resolveNowPlayingWideLyricViewport(120.dp)
        assertTrue(viewport.offset < 120.dp)
        assertTrue(viewport.topFadeLength + viewport.bottomFadeLength < 120.dp * 0.5f)
        val tabletViewport = resolveNowPlayingWideLyricViewport(800.dp)
        assertTrue(tabletViewport.offset <= 72.dp)
        assertTrue(tabletViewport.topFadeLength <= 132.dp)
        assertTrue(tabletViewport.bottomFadeLength <= 220.dp)
    }

    @Test
    fun `top bar actions fit a narrow player pane without changing roomy panes`() {
        assertEquals(40.dp, resolveNowPlayingTopBarButtonSize(160.dp, 58.dp, commentAvailable = true))
        assertEquals(48.dp, resolveNowPlayingTopBarButtonSize(160.dp, 48.dp, commentAvailable = false))
        assertEquals(58.dp, resolveNowPlayingTopBarButtonSize(340.dp, 58.dp, commentAvailable = true))
    }

    @Test
    fun `phone header actions leave room for the track identity`() {
        assertEquals(40.dp, resolveNowPlayingPhoneTopActionButtonSize(240.dp, 58.dp, commentAvailable = true))
        assertEquals(48.dp, resolveNowPlayingPhoneTopActionButtonSize(240.dp, 48.dp, commentAvailable = false))
        assertEquals(58.dp, resolveNowPlayingPhoneTopActionButtonSize(400.dp, 58.dp, commentAvailable = true))
    }

    @Test
    fun `phone specialization uses smallest screen width instead of short window height`() {
        assertTrue(isNowPlayingPhoneLandscape(isLandscape = true, smallestScreenWidthDp = 360))
        assertFalse(isNowPlayingPhoneLandscape(isLandscape = false, smallestScreenWidthDp = 360))
        assertFalse(isNowPlayingPhoneLandscape(isLandscape = true, smallestScreenWidthDp = 600))
        assertFalse(isNowPlayingPhoneLandscape(isLandscape = true, smallestScreenWidthDp = 800))
        assertTrue(resolveNowPlayingWideLayoutSpec(840.dp, 560.dp, phoneLandscape = true).compactHeight)
    }

    @Test
    fun `windows too narrow for two panes keep the portrait player`() {
        assertTrue(isNowPlayingLandscape(Configuration.ORIENTATION_LANDSCAPE, 480.dp))
        assertFalse(isNowPlayingLandscape(Configuration.ORIENTATION_LANDSCAPE, 479.dp))
        assertFalse(isNowPlayingLandscape(Configuration.ORIENTATION_PORTRAIT, 900.dp))
    }

    @Test
    fun `phone landscape reduces controls while tablet and portrait keep previous sizes`() {
        val phone = resolveNowPlayingControlBaseSizes(true, true, false, false)
        val tablet = resolveNowPlayingControlBaseSizes(false, true, false, false)
        val shortTablet = resolveNowPlayingControlBaseSizes(false, true, true, false)
        val portrait = resolveNowPlayingControlBaseSizes(false, false, false, false)
        assertEquals(36.dp, phone.secondaryButtonSize)
        assertEquals(44.dp, phone.primaryButtonSize)
        assertEquals(20.dp, phone.iconSize)
        assertTrue(phone.spacing < tablet.spacing)
        assertEquals(46.dp, tablet.secondaryButtonSize)
        assertEquals(56.dp, tablet.primaryButtonSize)
        assertEquals(42.dp, shortTablet.secondaryButtonSize)
        assertEquals(52.dp, shortTablet.primaryButtonSize)
        assertEquals(56.dp, portrait.primaryButtonSize)
        // 主键在所有布局下都应明显大于两侧按钮
        listOf(phone, tablet, shortTablet, portrait).forEach { sizes ->
            assertTrue(sizes.primaryButtonSize >= sizes.secondaryButtonSize * 1.2f)
        }
    }

    @Test
    fun `only phone landscape uses the left pointing back icon`() {
        assertSame(Icons.AutoMirrored.Outlined.ArrowBack, nowPlayingBackIcon(phoneLandscape = true))
        assertSame(Icons.Outlined.KeyboardArrowDown, nowPlayingBackIcon(phoneLandscape = false))
    }

    @Test
    fun `cover leaves vertical breathing room without consuming control space`() {
        assertEquals(8.dp, resolveNowPlayingWideLayoutSpec(840.dp, 360.dp, phoneLandscape = true).coverVerticalPadding)
        assertEquals(8.dp, resolveNowPlayingWideLayoutSpec(1280.dp, 800.dp).coverVerticalPadding)
    }
}
