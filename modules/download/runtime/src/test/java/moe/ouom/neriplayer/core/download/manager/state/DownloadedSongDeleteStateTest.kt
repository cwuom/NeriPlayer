package moe.ouom.neriplayer.core.download.manager.state

import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedSongDeleteStateTest {
    @Test
    fun `overlapping deletions of one song release only after the last end`() {
        val state = DownloadedSongDeleteState()
        assertFalse(state.hasDeletions())

        state.beginDeletion("a")
        state.beginDeletion("a")
        assertTrue(state.isDeleting("a"))
        assertTrue(state.hasDeletions())

        state.endDeletion("a")
        assertTrue(state.isDeleting("a"))
        state.endDeletion("a")
        assertFalse(state.isDeleting("a"))
        assertFalse(state.hasDeletions())

        state.endDeletion("missing")
        assertFalse(state.isDeleting("missing"))
    }

    @Test
    fun `delete ids are unique and increasing`() {
        val state = DownloadedSongDeleteState()

        assertEquals(1L, state.nextDeleteId())
        assertEquals(2L, state.nextDeleteId())
    }

    @Test
    fun `progress can be replaced or transformed`() {
        val state = DownloadedSongDeleteState()
        val progress = DownloadedSongDeleteProgress(
            deleteId = 3L,
            phase = DownloadedSongDeletePhase.READING_DELETE_PLAN,
            requestedSongCount = 2
        )
        assertNull(state.progress.value)

        state.publishProgress(progress)
        state.updateProgress { current -> current?.copy(phase = DownloadedSongDeletePhase.FAILED) }
        assertEquals(DownloadedSongDeletePhase.FAILED, state.progress.value?.phase)

        state.publishProgress(null)
        assertNull(state.progress.value)
    }

    @Test
    fun `failure dismissal flag is published`() {
        val state = DownloadedSongDeleteState()
        assertFalse(state.failureDismissed.value)

        state.updateFailureDismissed(true)
        assertTrue(state.failureDismissed.value)
        state.updateFailureDismissed(false)
        assertFalse(state.failureDismissed.value)
    }

    @Test
    fun `visibility and mutex are stable per owner`() {
        val state = DownloadedSongDeleteState()

        assertFalse(state.visibility.hasActiveDeletions())
        assertFalse(state.mutex.isLocked)
    }
}
