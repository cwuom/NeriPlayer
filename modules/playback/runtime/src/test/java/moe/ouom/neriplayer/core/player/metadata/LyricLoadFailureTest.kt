package moe.ouom.neriplayer.core.player.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `the player itself does not have to ask`() = runTest { LyricLoadFailure.note(Unit) }
}
