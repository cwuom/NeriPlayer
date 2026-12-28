@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.lan.timing.LanHardwareAudioClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.verify
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanMedia3AudioEngineOutputLossTest {
    @Test fun aPauseExplainedByTheLossOfAudioFocusIsOnlyAnInterruption() = playingEngine { player ->
        player.pausesItsOutput()
        advance(400)
        assertEquals("the check must wait for the player's reason", emptyList<String>(), player.reports)

        player.explains { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) }
        advance(2_000)

        assertEquals(listOf("interrupted"), player.reports)
    }

    @Test fun theSameLossIsReportedOnceEvenIfThePlayerRepeatsItAfterAPause() = playingEngine { player ->
        player.pausesItsOutput()
        player.explains { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) }
        player.explains { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        player.explains { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) }
        advance(2_000)
        assertEquals(listOf("interrupted"), player.reports)

        player.explains { onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
        player.explains { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) }
        advance(0)
        assertEquals("the next start lost the focus again", listOf("interrupted", "interrupted"), player.reports)
    }

    @Test fun aPhoneCallIsOnlyAnInterruption() = playingEngine { player ->
        player.pausesItsOutput()
        advance(400)

        player.explains { onPlaybackSuppressionReasonChanged(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) }
        advance(2_000)
        assertEquals(listOf("interrupted"), player.reports)

        player.explains { onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) }
        advance(2_000)
        assertEquals("another player took over during the call", listOf("interrupted"), player.reports)
    }

    @Test fun aPauseThePlayerDoesNotExplainIsReportedOnceAsAFault() = playingEngine { player ->
        player.pausesItsOutput()
        advance(200)
        assertEquals(emptyList<String>(), player.reports)

        player.explains {}
        advance(0)
        assertEquals("nothing left to wait for", listOf("error"), player.reports)

        advance(2_000)
        assertEquals(listOf("error"), player.reports)
    }

    @Test fun aPlayerThatNeverAnswersIsReportedAsAFault() = playingEngine { player ->
        player.pausesItsOutput()

        advance(1_300)

        assertEquals(listOf("error"), player.reports)
    }

    @Test fun anyOtherLossIsReportedByTheNextCheck() = playingEngine { player ->
        player.clock.failPreroll(checkNotNull(player.clock.plan), "route-changed")

        advance(200)

        assertEquals(listOf("error"), player.reports)
    }

    private fun advance(milliseconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))

    /** 播放线程停在暂停输出的那一步，直到测试让它说明原因 */
    private class FakePlayer(
        val clock: LanHardwareAudioClock,
        val reports: List<String>,
        private val listener: Player.Listener,
        private val playbackLooper: Looper,
    ) {
        fun pausesItsOutput() = clock.pausedPreroll(checkNotNull(clock.plan))

        fun explains(event: Player.Listener.() -> Unit) {
            Handler(Looper.getMainLooper()).post { listener.event() }
            shadowOf(playbackLooper).idle()
        }
    }

    private fun playingEngine(block: (FakePlayer) -> Unit) {
        val playback = HandlerThread("fake-playback").apply { start() }
        shadowOf(playback.looper).pause()
        val player = mock(ExoPlayer::class.java)
        `when`(player.playbackLooper).thenReturn(playback.looper)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.currentMediaItem).thenReturn(MediaItem.Builder().setMediaId("song").build())
        val file = File.createTempFile("lan-output-loss-", ".flac").apply { writeBytes(ByteArray(8)) }
        mockConstruction(ExoPlayer.Builder::class.java, withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(player)
        }.use {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val reports = mutableListOf<String>()
            val audio = LanMedia3AudioEngine(context, true, { _, _, _ -> }, {}, { reports += "ended" }, { reports += "error" },
                { reports += "interrupted" })
            try {
                assertTrue(runBlocking(Dispatchers.Main.immediate) { audio.prepareFile("song", file, "audio/flac", 0) })
                val listener = ArgumentCaptor.forClass(Player.Listener::class.java)
                verify(player).addListener(listener.capture())
                val clock = audio.outputTimingForTest.hardware
                clock.bindOutput()
                assertTrue(clock.armPreroll(1))
                audio.markOutputCommittedForTest()

                block(FakePlayer(clock, reports, listener.value, playback.looper))
            } finally {
                audio.release()
                playback.quit()
                file.delete()
            }
        }
    }
}
