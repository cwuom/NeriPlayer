package moe.ouom.neriplayer.core.player.audio.focus

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import android.provider.Settings
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.output.BackgroundAudioAnchor
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** 系统打开“多应用同时播放”后不再通知失去焦点，靠播放列表的变化来停下 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], manifest = Config.NONE)
class SystemMixedPlaybackGuardTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val audio = shadowOf(application.getSystemService(AudioManager::class.java))
    private val port = FakePort()
    private val guard = SystemMixedPlaybackGuard(application, port)

    init {
        systemMultiSound(true)
    }

    @Test
    fun `another app that starts playing pauses the music`() {
        startMusic()
        sounds(OWN, OTHER)
        assertEquals(0, port.pauses)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `nothing happens while the system reports focus itself`() {
        systemMultiSound(false)
        startMusic()
        sounds(OWN, OTHER)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `mixed playback keeps the music going`() {
        port.mixed = true
        startMusic()
        sounds(OWN, OTHER)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `a short sound does not pause the music`() {
        startMusic()
        sounds(OWN, OTHER)
        idle(400)
        sounds(OWN)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `another sound that comes and goes does not put off the pause`() {
        startMusic()
        sounds(OWN, OTHER)
        idle(500)
        sounds(OWN, OTHER, OTHER)
        idle(400)
        assertEquals(0, port.pauses)
        sounds(OWN, OTHER)
        idle(200)
        assertEquals(1, port.pauses)
    }

    @Test
    fun `short sounds with silence in between never pause the music`() {
        startMusic()
        repeat(5) {
            sounds(OWN, OTHER)
            idle(600)
            sounds(OWN)
            idle(600)
        }
        assertEquals(0, port.pauses)
    }

    @Test
    fun `an app that takes over right after a tolerated one stops is noticed`() {
        sounds(OTHER)
        startMusic(OWN, OTHER)
        sounds(OWN)
        idle(200)
        sounds(OWN, OTHER)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `a tolerated app stays tolerated when our sound stops just before the state says so`() {
        sounds(OTHER)
        startMusic(OWN, OTHER)
        sounds(OTHER)
        port.playing = false
        guard.onIsPlayingChanged(false)
        idle(300)

        port.playing = true
        sounds(OWN, OTHER)
        guard.onIsPlayingChanged(true)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `a waiting request is sent when nothing changed meanwhile`() {
        queueRequestBeforeStart()
        guard.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        runQueued()
        assertNotNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `a waiting request is dropped when playback is paused again`() {
        queueRequestBeforeStart()
        guard.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        guard.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        runQueued()
        assertNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `a waiting request is dropped when the guard is stopped`() {
        queueRequestBeforeStart()
        guard.stop()
        runQueued()
        assertNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `a waiting request is dropped when mixed playback is allowed meanwhile`() {
        queueRequestBeforeStart()
        port.mixed = true
        runQueued()
        assertNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `a waiting request is dropped when USB playback already holds focus`() {
        queueRequestBeforeStart()
        port.usbFocus = true
        runQueued()
        assertNull(audio.lastAudioFocusRequest)
    }

    private fun queueRequestBeforeStart() {
        port.queued = mutableListOf()
        sounds(OTHER)
        guard.beforePlaybackStart(playWhenReady = false)
        assertEquals(1, port.queued?.size)
    }

    private fun runQueued() = port.queued.orEmpty().forEach { it() }

    @Test
    fun `sounds that are not media are ignored`() {
        startMusic()
        sounds(OWN, AudioAttributes.USAGE_ASSISTANCE_SONIFICATION, AudioAttributes.USAGE_GAME)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `an app that keeps playing from before does not stop the music again and again`() {
        sounds(OTHER)
        startMusic(OWN, OTHER)
        settle()
        assertEquals(0, port.pauses)

        sounds(OWN)
        settle()
        sounds(OWN, OTHER)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `an app that starts during a quick song change is still noticed`() {
        startMusic()
        stopMusic()
        idle(300)
        startMusic(OWN, OTHER)
        assertEquals(1, port.pauses)
    }

    @Test
    fun `an app that starts in the first second is noticed`() {
        port.playing = true
        guard.beforePlaybackStart(playWhenReady = false)
        playWhenReady()
        idle(200)
        sounds(OWN, OTHER)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `an app that starts while the first song is still loading is noticed`() {
        sounds(OTHER)
        guard.beforePlaybackStart(playWhenReady = false)
        playWhenReady()
        sounds()
        idle(3_000)
        sounds(OTHER)
        settle()
        assertEquals(0, port.pauses)

        port.playing = true
        sounds(OWN, OTHER)
        guard.onIsPlayingChanged(true)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `mixed playback turned off while playing takes effect at once`() {
        port.mixed = true
        startMusic()
        port.mixed = false
        sounds(OWN, OTHER)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `turning mixed playback off asks an app that already plays along to stop`() {
        port.mixed = true
        startMusic()
        guard.beforePlayerTakesFocus()
        sounds(OWN, OTHER)
        settle()
        guard.beforePlayerTakesFocus()
        assertNull(audio.lastAudioFocusRequest)

        port.mixed = false
        guard.beforePlayerTakesFocus()
        assertEquals(AudioAttributes.USAGE_UNKNOWN, audio.lastAudioFocusRequest.audioFocusRequest.audioAttributes.usage)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `nobody is asked to stop when the music plays alone`() {
        startMusic()
        guard.beforePlayerTakesFocus()
        assertNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `the system switch turned on while playing takes effect at once`() {
        systemMultiSound(false)
        startMusic()
        systemMultiSound(true)
        sounds(OWN, OTHER)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `our own silent sound is not taken for another app`() {
        startMusic()
        port.anchors = 1
        sounds(OWN, OWN)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `an app that starts while the song is buffering pauses it once it sounds`() {
        startMusic()
        port.playing = false
        guard.onIsPlayingChanged(false)
        sounds()
        sounds(OTHER)
        settle()
        assertEquals(0, port.pauses)

        port.playing = true
        sounds(OWN, OTHER)
        guard.onIsPlayingChanged(true)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `pressing play right after being paused is respected`() {
        startMusic()
        sounds(OWN, OTHER)
        settle()
        assertEquals(1, port.pauses)

        startMusic(OWN, OTHER)
        settle()
        assertEquals(1, port.pauses)
    }

    @Test
    fun `a stopped guard no longer reacts`() {
        startMusic()
        guard.stop()
        sounds(OWN, OTHER)
        settle()
        assertEquals(0, port.pauses)
    }

    @Test
    fun `starting the music asks other apps to stop with a request the system does not hide`() {
        sounds(OTHER)
        guard.beforePlaybackStart(playWhenReady = false)

        val request = checkNotNull(audio.lastAudioFocusRequest).audioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, request.focusGain)
        assertEquals(AudioAttributes.USAGE_UNKNOWN, request.audioAttributes.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_UNKNOWN, request.audioAttributes.contentType)
        assertSame(request, audio.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun `starting the music leaves focus alone when there is nobody to ask`() {
        guard.beforePlaybackStart(playWhenReady = false)
        assertNull(audio.lastAudioFocusRequest)

        sounds(OTHER)
        port.mixed = true
        guard.beforePlaybackStart(playWhenReady = false)
        port.mixed = false
        systemMultiSound(false)
        guard.beforePlaybackStart(playWhenReady = false)
        assertNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `a player that still holds focus gives it back before others are asked`() {
        startMusic(OWN, OTHER)
        guard.beforePlaybackStart(playWhenReady = true)
        assertNull(audio.lastAudioFocusRequest)

        stopMusic()
        guard.beforePlaybackStart(playWhenReady = false)
        assertNotNull(audio.lastAudioFocusRequest)
        assertEquals(listOf("give back", "ask"), port.steps)
    }

    @Test
    fun `the player port counts its own sound`() {
        PlayerTestEnvironment.install()
        val fake = FakeExoPlayer().apply { isPlaying = true; playWhenReady = true }
        fake.installInto(PlayerManager, application) {
            val real = PlayerManagerSystemMixedPlaybackPort
            assertFalse(real.allowsMixedPlayback())
            assertTrue(real.isPlaying())
            assertEquals(1, real.playerSoundCount())
            assertEquals(BackgroundAudioAnchor.playingCount, real.silentAnchorCount())
        }
    }

    private fun startMusic(vararg usages: Int = intArrayOf(OWN)) {
        port.playing = true
        playWhenReady()
        sounds(*usages)
        settle()
    }

    private fun playWhenReady() =
        guard.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)

    private fun stopMusic() {
        port.playing = false
        guard.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
    }

    private fun sounds(vararg usages: Int) = audio.setActivePlaybackConfigurationsFor(
        usages.map { AudioAttributes.Builder().setUsage(it).build() }, true
    )

    private fun systemMultiSound(on: Boolean) {
        Settings.System.putInt(application.contentResolver, "multi_sounds_play", if (on) 1 else 0)
    }

    /** 先等自己的声音确认，再等别的声音持续满一秒 */
    private fun settle() = idle(2_100)

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private inner class FakePort : SystemMixedPlaybackPort {
        var mixed = false
        var anchors = 0
        val steps = mutableListOf<String>()
        var usbFocus = false
        /** 不为空时请求先排队，由测试决定何时执行 */
        var queued: MutableList<() -> Unit>? = null
        var playing = false
        var pauses = 0

        override fun allowsMixedPlayback() = mixed
        override fun isPlaying() = playing
        override fun playerSoundCount() = 1
        override fun silentAnchorCount() = anchors
        override fun givePlayerFocusBack() {
            steps += "give back"
        }

        override fun runInPlayerOrder(action: () -> Unit) {
            steps += "ask"
            queued?.add(action) ?: action()
        }

        override fun holdsUsbFocus() = usbFocus

        override fun pauseForOtherApp() {
            pauses++
            stopMusic()
        }
    }

    private companion object {
        const val OWN = AudioAttributes.USAGE_MEDIA
        const val OTHER = AudioAttributes.USAGE_MEDIA
    }
}
