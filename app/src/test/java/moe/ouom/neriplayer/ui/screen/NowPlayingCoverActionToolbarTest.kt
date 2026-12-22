package moe.ouom.neriplayer.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopGrid
import moe.ouom.neriplayer.ui.screen.nowplaying.PlaybackActionToolbarLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingCoverToolbarLayoutSpec
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.toolbarHorizontalInset
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.toolbarPreferredPadding
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.toolbarRowArrangement
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.toolbarRowVerticalPadding
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.toolbarVerticalInset
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.resolveNowPlayingCoverToolbarLayoutSpec
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.toolbarWidthFraction
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class NowPlayingCoverActionToolbarTest {
    @Test
    fun `expanded landscape narrows the action row while compact and portrait keep full width`() {
        assertEquals(0.9f, toolbarWidthFraction(spec(wide = true)), 0f)
        assertEquals(1f, toolbarWidthFraction(spec(wide = true).copy(compactHeight = true)), 0f)
        assertEquals(1f, toolbarWidthFraction(spec()), 0f)
        assertEquals(1f, toolbarWidthFraction(spec(compact = true, docked = true)), 0f)
    }

    @Test
    fun `toolbar layout preserves configured targets and disables the dock only in short height`() {
        val expanded = resolveNowPlayingCoverToolbarLayoutSpec(
            true, false, true, 22.dp, 56.dp, false
        )
        val short = resolveNowPlayingCoverToolbarLayoutSpec(
            true, false, true, 22.dp, 56.dp, true
        )
        val portrait = resolveNowPlayingCoverToolbarLayoutSpec(
            false, true, true, 22.dp, 56.dp, false
        )
        val undocked = resolveNowPlayingCoverToolbarLayoutSpec(
            false, false, false, 22.dp, 56.dp, false
        )
        assertTrue(expanded.docked)
        assertTrue(portrait.docked)
        assertFalse(short.docked)
        assertFalse(undocked.docked)
        assertTrue(expanded.wideLandscape)
        assertTrue(short.compactHeight)
        assertTrue(portrait.compactPortrait)
        listOf(expanded, short, portrait, undocked).forEach { layout ->
            assertEquals(22.dp, layout.iconSize)
            assertEquals(56.dp, layout.minimumTouchTarget)
        }
        assertEquals(0.dp, toolbarRowVerticalPadding(short))
        assertEquals(12.dp, toolbarRowVerticalPadding(expanded))
    }

    @Test
    fun `narrow tablet keeps the original toolbar geometry`() {
        val narrow = resolveNowPlayingCoverToolbarLayoutSpec(false, false, false, 20.dp, 48.dp, false)
        assertFalse(narrow.wideLandscape)
        assertEquals(1f, toolbarWidthFraction(narrow), 0f)
        assertEquals(6.dp, toolbarPreferredPadding(narrow))
        assertEquals(8.dp, toolbarRowVerticalPadding(narrow))
        assertSame(Arrangement.SpaceBetween, toolbarRowArrangement(layout(), narrow))
    }

    @Test
    fun `toolbar padding preserves compact and docked layouts`() {
        assertEquals(8.dp, toolbarVerticalInset(spec()))
        assertEquals(8.dp, toolbarVerticalInset(spec(compact = true)))
        assertEquals(0.dp, toolbarVerticalInset(spec(compact = true).copy(compactHeight = true)))
        assertEquals(0.dp, toolbarVerticalInset(spec(wide = true)))
        assertEquals(0.dp, toolbarPreferredPadding(spec(compact = true)))
        assertEquals(6.dp, toolbarPreferredPadding(spec()))
        assertEquals(18.dp, toolbarPreferredPadding(spec(docked = true)))
        assertEquals(18.dp, toolbarPreferredPadding(spec(wide = true)))
        assertEquals(8.dp, toolbarRowVerticalPadding(spec()))
        assertEquals(12.dp, toolbarRowVerticalPadding(spec(docked = true)))
        assertEquals(12.dp, toolbarRowVerticalPadding(spec(wide = true)))
    }

    @Test
    fun `equal width slots override spaced action arrangement`() {
        assertSame(Arrangement.Start, toolbarRowArrangement(layout(equalSlots = true), spec(docked = true)))
        assertSame(Arrangement.SpaceBetween, toolbarRowArrangement(layout(), spec()))
        assertSame(Arrangement.SpaceEvenly, toolbarRowArrangement(layout(), spec(docked = true)))
        assertSame(Arrangement.SpaceEvenly, toolbarRowArrangement(layout(), spec(wide = true)))
    }

    @Test
    fun `half folded toolbar shares the transport columns in every orientation`() {
        listOf(spec(), spec(wide = true), spec(compact = true)).forEach { flat ->
            val tabletop = flat.copy(compactHeight = true, tabletop = true)
            assertSame(NowPlayingTabletopGrid, toolbarRowArrangement(layout(), tabletop))
            assertEquals(1f, toolbarWidthFraction(tabletop), 0f)
            assertEquals(0.dp, toolbarHorizontalInset(tabletop))
            assertEquals(0.dp, toolbarPreferredPadding(tabletop))
            assertEquals(0.dp, toolbarVerticalInset(tabletop))
        }
        assertSame(Arrangement.Start, toolbarRowArrangement(layout(equalSlots = true), spec().copy(tabletop = true)))
        assertEquals(16.dp, toolbarHorizontalInset(spec()))
        assertEquals(0.dp, toolbarHorizontalInset(spec(wide = true)))
    }

    @Test
    fun `short landscape removes decorative padding while keeping action slots`() {
        val compactLandscape = spec(wide = true).copy(compactHeight = true)
        assertEquals(0.dp, toolbarPreferredPadding(compactLandscape))
        assertEquals(0.dp, toolbarRowVerticalPadding(compactLandscape))
        assertSame(Arrangement.SpaceEvenly, toolbarRowArrangement(layout(), compactLandscape))
    }

    private fun spec(
        wide: Boolean = false,
        compact: Boolean = false,
        docked: Boolean = false
    ) = NowPlayingCoverToolbarLayoutSpec(wide, compact, docked, 20.dp, 48.dp)

    private fun layout(equalSlots: Boolean = false) =
        PlaybackActionToolbarLayout(6.dp, 48.dp, 20.dp, equalSlots)
}
