package moe.ouom.neriplayer.ui.feedback

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SnackbarRoomTest {
    private val room = SnackbarRoom()

    @Test
    fun theNewestWindowDraws() {
        assertTrue(room.isTop(SnackbarRoom.SCENE))
        val (sheet, dialog) = List(2) { room.nextOrder() }
        room.enter(dialog)
        room.enter(sheet)
        assertEquals(listOf(false, false, true), listOf(SnackbarRoom.SCENE, sheet, dialog).map(room::isTop))
        room.leave(dialog)
        assertTrue(room.isTop(sheet))
        room.leave(sheet)
        assertTrue(room.isTop(SnackbarRoom.SCENE))
        assertFalse(room.isTop(sheet))
    }

    @Test
    fun itStaysAboveEverythingInItsOwnWindow() {
        val scene = mock(View::class.java)
        val dialog = mock(View::class.java)
        room.bottom = 2_000f
        room.system = 100
        assertEquals(100f, room.lift(scene, covered = 0))
        assertEquals("above the bar and the mini player", 300f, room.lift(scene, covered = 300))
        room.place("a", scene, 1_600f)
        room.place("b", scene, 1_500f)
        assertEquals("above both snackbars of the app", 500f, room.lift(scene, covered = 300))
        assertEquals("those of another window do not matter", 100f, room.lift(dialog, covered = 0))
        room.place("a", scene, null)
        room.place("b", scene, null)
        assertEquals(300f, room.lift(scene, covered = 300))
    }
}
