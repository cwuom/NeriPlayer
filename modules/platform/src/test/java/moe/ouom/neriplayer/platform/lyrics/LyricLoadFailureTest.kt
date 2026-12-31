package moe.ouom.neriplayer.platform.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricLoadFailureTest {
    private val lines = listOf(LyricEntry("晴天", 100L, 400L))

    @Test
    fun `a song without lyrics and lyrics that could not be loaded are told apart`() = runTest {
        assertEquals(emptyList<LyricEntry>(), LyricLoadFailure.watch { emptyList() })
        assertNull(LyricLoadFailure.watch { withContext(Dispatchers.IO) { LyricLoadFailure.note(Unit) }; emptyList() })
    }

    @Test
    fun `lyrics found at the next place are good`() = runTest {
        assertEquals(lines, LyricLoadFailure.watch { LyricLoadFailure.note(Unit); lines })
    }

    @Test
    fun `the player itself does not have to ask`() = runTest {
        assertEquals("nothing", LyricLoadFailure.note(instead = "nothing"))
    }

    @Test
    fun `a failure reaches everyone who is waiting for these lyrics`() = runTest {
        assertNull(LyricLoadFailure.watch { LyricLoadFailure.attempt { LyricLoadFailure.note(lines) }; emptyList() })

        val whole = LyricLoadFailure.attempt { lines }
        assertEquals(lines to false, whole.result to whole.hasFailed)
        assertTrue(LyricLoadFailure.attempt { LyricLoadFailure.note(lines) }.hasFailed)
        assertFalse("the one before does not count", LyricLoadFailure.attempt { lines }.hasFailed)
    }

    @Test
    fun `a server that is too busy has not answered, one that knows no such song has`() {
        assertEquals(listOf(429, 500, 503), listOf(200, 400, 404, 429, 500, 503).filter(LyricLoadFailure::isUnanswered))
    }
}
