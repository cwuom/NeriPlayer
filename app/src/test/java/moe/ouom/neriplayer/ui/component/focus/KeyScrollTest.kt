package moe.ouom.neriplayer.ui.component.focus

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyScrollTest {
    @Test
    fun aRowInTheMiddleStaysWhereItIs() = assertEquals(0f, keyScrollDistance(300f, 100f, 1000f), 0f)

    @Test
    fun aRowNearTheBottomIsLiftedAboveTheMiniPlayer() = assertEquals(150f, keyScrollDistance(800f, 100f, 1000f), 0f)

    @Test
    fun aRowNearTheTopIsPulledDown() = assertEquals(-250f, keyScrollDistance(0f, 100f, 1000f), 0f)

    @Test
    fun aTallItemIsCentred() = assertEquals(-200f, keyScrollDistance(0f, 600f, 1000f), 0f)
}
