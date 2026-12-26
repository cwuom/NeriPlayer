package moe.ouom.neriplayer.core.player.hold

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayingSongVolumeTest {
    private val asked = mutableListOf<String>()

    @Test
    fun `the volume is known for the playing song only`() = runTest {
        val volumes = mapOf(song(1) to "1234-5678", song(2) to null)
        val volume = PlayingSongVolume { url -> asked += url; volumes[url] }
        val playing = MutableStateFlow<String?>(null)
        backgroundScope.launch { volume.follow(playing) }

        playing.value = song(1)
        runCurrent()
        assertEquals("1234-5678", volume.nameOf(song(1)))
        assertNull(volume.nameOf(song(2)))
        assertNull(volume.nameOf(null))

        playing.value = song(2)
        runCurrent()
        assertNull("the library does not know it", volume.nameOf(song(2)))
        assertNull("no longer playing", volume.nameOf(song(1)))

        listOf("https://example.com/a.mp3", "/storage/1234-5678/a.mp3", null).forEach { url ->
            playing.value = url
            runCurrent()
        }
        assertEquals("only media library songs need the question", listOf(song(1), song(2)), asked)
    }

    @Test
    fun `an answer that comes after the next song started is dropped`() = runTest {
        val late = CompletableDeferred<String>()
        val volume = PlayingSongVolume { url -> if (url == song(1)) late.await() else "external_primary" }
        val playing = MutableStateFlow<String?>(song(1))
        backgroundScope.launch { volume.follow(playing) }
        runCurrent()
        assertNull("still asking", volume.nameOf(song(1)))

        playing.value = song(2)
        runCurrent()
        late.complete("1234-5678")
        runCurrent()

        assertEquals("external_primary", volume.nameOf(song(2)))
        assertNull(volume.nameOf(song(1)))
    }

    private fun song(id: Int) = "content://media/external/audio/media/$id"
}
