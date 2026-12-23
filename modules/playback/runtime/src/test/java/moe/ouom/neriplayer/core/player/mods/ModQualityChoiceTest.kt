package moe.ouom.neriplayer.core.player.mods

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PreferredQualityKeys
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModQualityChoiceTest {
    private val song = SongItem(1L, "song", "artist", "Netease", 1L, 200_000L, null)
    private val settings = PreferredQualityKeys("exhigh", youtube = "high", bili = "high")

    private class Answers(override var choosesQuality: Boolean = true, var answer: String?) : ModGate {
        val asked = mutableListOf<String>()
        override val asksBeforePlay = false
        override val asksBeforeDownload = false
        override suspend fun mayPlay(song: SongItem) = true
        override suspend fun mayDownload(song: SongItem) = true
        override fun downloaded(song: SongItem) = Unit
        override suspend fun quality(song: SongItem, preferred: String, network: TrafficNetworkType): String? {
            asked += "$preferred ${network.name}"
            return answer
        }
    }

    private suspend fun ModQualityChoice.choose(asks: Boolean = true, song: SongItem = this@ModQualityChoiceTest.song, usual: String = "exhigh") =
        choose(song, asks, settings, usual = { usual }, network = { TrafficNetworkType.MOBILE })

    @Test
    fun `without an answer the settings apply`() = runTest {
        val answers = Answers(choosesQuality = false, answer = "standard")
        val choice = ModQualityChoice { answers }
        choice.choose()
        answers.choosesQuality = true
        choice.choose(asks = false)
        choice.choose(song = song.copy(album = "Local", mediaUri = "file:///music/a.mp3", localFilePath = "/music/a.mp3"))
        assertEquals(emptyList<String>(), answers.asked)
        answers.answer = null
        choice.choose()
        assertEquals(listOf("exhigh MOBILE"), answers.asked)
        assertNull(choice.keyFor(PlaybackAudioSource.NETEASE, settings))
    }

    @Test
    fun `the answer holds until the next song or until the user picks a quality`() = runTest {
        val answers = Answers(answer = "standard")
        val choice = ModQualityChoice { answers }
        choice.choose()
        assertEquals("standard", choice.keyFor(PlaybackAudioSource.NETEASE, settings))
        assertEquals("low", choice.keyFor(PlaybackAudioSource.YOUTUBE_MUSIC, settings))
        assertEquals("low", choice.keyFor(PlaybackAudioSource.BILIBILI, settings))
        assertNull("the user has the last word", choice.keyFor(PlaybackAudioSource.NETEASE, settings.copy(netease = "lossless")))
        answers.answer = "hires"
        choice.choose()
        assertEquals("very_high", choice.keyFor(PlaybackAudioSource.YOUTUBE_MUSIC, settings))
        assertEquals("hires", choice.keyFor(PlaybackAudioSource.BILIBILI, settings))
        choice.choose(asks = false)
        assertNull(choice.keyFor(PlaybackAudioSource.NETEASE, settings))
        choice.choose()
        choice.forget()
        assertNull("the user just picked another one in the player", choice.keyFor(PlaybackAudioSource.NETEASE, settings))
    }

    @Test
    fun `a mod that was switched off no longer decides`() = runTest {
        val answers = Answers(answer = "standard")
        val choice = ModQualityChoice { answers }
        choice.choose()
        answers.choosesQuality = false
        assertNull(choice.keyFor(PlaybackAudioSource.NETEASE, settings))
        answers.choosesQuality = true
        assertTrue("a mod had chosen", choice.forget())
        assertNull(choice.keyFor(PlaybackAudioSource.NETEASE, settings))
        assertFalse(choice.forget())
    }

    @Test
    fun `levels of the other platforms are told in the words mods know`() {
        assertEquals("jymaster", modQualityLevel(PlaybackAudioSource.NETEASE, "jymaster"))
        val expected = mapOf("low" to "standard", "medium" to "exhigh", "high" to "exhigh", "very_high" to "exhigh", "dolby" to "hires", "lossless" to "lossless")
        for ((key, level) in expected) assertEquals(level, modQualityLevel(PlaybackAudioSource.BILIBILI, key))
        assertEquals(PreferredQualityKeys("exhigh", "high", "high"), ModQualityChoice.keysOf("exhigh"))
    }
}
