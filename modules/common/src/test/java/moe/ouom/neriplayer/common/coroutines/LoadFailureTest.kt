package moe.ouom.neriplayer.common.coroutines

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadFailureTest {
    private val lines = listOf("晴天")

    @Test
    fun `a song without lyrics and lyrics that could not be loaded are told apart`() = runTest {
        assertEquals(emptyList<String>(), LoadFailure.watch { emptyList<String>() })
        assertNull(LoadFailure.watch { withContext(Dispatchers.IO) { LoadFailure.note(Unit) }; emptyList<String>() })
    }

    @Test
    fun `lyrics found at the next place are good`() = runTest {
        assertEquals(lines, LoadFailure.watch { LoadFailure.note(Unit); lines })
    }

    @Test
    fun `the player itself does not have to ask`() = runTest {
        assertEquals("nothing", LoadFailure.note(instead = "nothing"))
    }

    @Test
    fun `a failure reaches everyone who is waiting for these lyrics`() = runTest {
        assertNull(LoadFailure.watch { LoadFailure.attempt { LoadFailure.note(lines) }; emptyList<String>() })

        val whole = LoadFailure.attempt { lines }
        assertEquals(lines to false, whole.result to whole.hasFailed)
        assertTrue(LoadFailure.attempt { LoadFailure.note(lines) }.hasFailed)
        assertFalse("the one before does not count", LoadFailure.attempt { lines }.hasFailed)
    }

    @Test
    fun `a server that is too busy has not answered, one that knows no such song has`() {
        assertEquals(listOf(429, 500, 503), listOf(200, 400, 404, 429, 500, 503).filter(LoadFailure::isUnanswered))
    }
}
