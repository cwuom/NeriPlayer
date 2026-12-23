package moe.ouom.neriplayer.core.player.lyrics.script

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.script.ChineseScript
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderLyricScriptTest {
    @Test
    fun `the converter follows the switch and the language`() = runTest(UnconfinedTestDispatcher()) {
        val enabled = MutableStateFlow(false)
        val languageChanges = MutableSharedFlow<Unit>()
        var script: ChineseScript? = ChineseScript.SIMPLIFIED
        val seen = mutableListOf<ChineseScriptConverter?>()
        val job = launch { readerConverters(enabled, languageChanges.onStart { emit(Unit) }) { script }.toList(seen) }
        assertEquals(listOf(null), seen)

        enabled.value = true
        languageChanges.emit(Unit)
        script = ChineseScript.TAIWAN
        languageChanges.emit(Unit)
        script = null
        languageChanges.emit(Unit)
        enabled.value = false
        job.cancel()

        assertEquals(listOf(null, ChineseScript.SIMPLIFIED.converter, ChineseScript.TAIWAN.converter, null), seen)
    }

    @Test
    fun `lyrics stay as they are before the player is set up`() {
        val lyrics = listOf(LyricEntry("愛", 0L, 1_000L))
        assertNull(ReaderLyricScript.converter.value)
        assertSame(lyrics, ReaderLyricScript.convert(lyrics))
    }
}
