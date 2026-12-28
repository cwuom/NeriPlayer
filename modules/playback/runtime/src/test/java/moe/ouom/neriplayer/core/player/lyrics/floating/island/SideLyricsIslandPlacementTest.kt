package moe.ouom.neriplayer.core.player.lyrics.floating.island

import org.junit.Assert.assertEquals
import org.junit.Test

class SideLyricsIslandPlacementTest {
    private val area = SideIslandArea(screenWidth = 1000, top = 100, bottom = 2100)

    @Test
    fun `position survives a round trip`() {
        val top = sideIslandTop(0.25f, area, handleHeight = 200, contentHeight = 600)

        assertEquals(550, top)
        assertEquals(0.25f, sideIslandPositionY(top, area, handleHeight = 200))
    }

    @Test
    fun `a tall island near the bottom moves up while the line stays put`() {
        assertEquals(1500, sideIslandTop(1f, area, handleHeight = 200, contentHeight = 600))
        assertEquals(1900, sideIslandTop(1f, area, handleHeight = 200, contentHeight = 200))
    }

    @Test
    fun `an island taller than the screen starts at the top`() {
        assertEquals(100, sideIslandTop(0.5f, area, handleHeight = 200, contentHeight = 5000))
        assertEquals(0f, sideIslandPositionY(100, SideIslandArea(1000, 100, 200), handleHeight = 200))
    }

    @Test
    fun `switching the reference edge keeps the island where it is`() {
        val offset = mirroredSideIslandOffset(300f, screenWidth = 1000, islandWidth = 120f, margin = 20f)

        assertEquals(540f, offset)
        assertEquals(300f, mirroredSideIslandOffset(offset, 1000, 120f, 20f))
    }

    @Test
    fun `releasing inside the screen snaps to the nearer edge`() {
        assertEquals(SideIslandRelease(onRightEdge = true, collapsed = false), release(200f, 640f))
        assertEquals(SideIslandRelease(onRightEdge = false, collapsed = false), release(640f, 200f))
    }

    @Test
    fun `pushing past the edge collapses on that edge`() {
        assertEquals(SideIslandRelease(onRightEdge = true, collapsed = true), release(-40f, 880f))
        assertEquals(SideIslandRelease(onRightEdge = true, collapsed = false), release(-39f, 879f))
    }

    @Test
    fun `a quick flick outward collapses only from the edge`() {
        assertEquals(true, release(-5f, 845f, outwardVelocity = 1200f).collapsed)
        assertEquals(false, release(-5f, 845f, outwardVelocity = 300f).collapsed)
        assertEquals(false, release(200f, 640f, outwardVelocity = 5000f).collapsed)
    }

    @Test
    fun `coming from the other side only switches sides however far it goes`() {
        assertEquals(SideIslandRelease(onRightEdge = false, collapsed = false), release(880f, -40f))
        assertEquals(
            SideIslandRelease(onRightEdge = false, collapsed = false),
            release(980f, -140f, outwardVelocity = -5000f)
        )
        assertEquals(
            SideIslandRelease(onRightEdge = false, collapsed = false),
            release(640f, 200f, outwardVelocity = -5000f)
        )
    }

    @Test
    fun `without room to move the island stays at the top`() {
        assertEquals(0f, sideIslandPositionY(100, SideIslandArea(1000, 100, 300), handleHeight = 200))
    }

    @Test
    fun `each edge has its own inset`() {
        val area = SideIslandArea(1000, 100, 2100, leftInset = 30, rightInset = 70)
        assertEquals(30, area.edgeInset(onRightEdge = false))
        assertEquals(70, area.edgeInset(onRightEdge = true))
    }

    @Test
    fun `released exactly in the middle it stays on its edge`() {
        assertEquals(SideIslandRelease(onRightEdge = true, collapsed = false), release(420f, 420f))
    }

    @Test
    fun `a flick collapses from the edge itself and at the required speed`() {
        assertEquals(true, release(0f, 840f, outwardVelocity = 1000f).collapsed)
        assertEquals(false, release(0f, 840f, outwardVelocity = 999f).collapsed)
        assertEquals(false, release(1f, 839f, outwardVelocity = 1000f).collapsed)
    }

    private fun release(edgeOffset: Float, oppositeOffset: Float, outwardVelocity: Float = 0f) =
        resolveSideIslandRelease(
            onRightEdge = true,
            edgeOffset = edgeOffset,
            oppositeOffset = oppositeOffset,
            outwardVelocity = outwardVelocity,
            collapseDistance = 40f,
            flingVelocity = 1000f
        )
}
