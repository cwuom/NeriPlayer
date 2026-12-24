@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.audio.focus

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 用真实的 ExoPlayer 检查系统输出：重复下发焦点策略不能把让给别的应用的焦点抢回来 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], manifest = Config.NONE)
class SystemOutputAudioFocusTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val audioManager: ShadowAudioManager =
        shadowOf(application.getSystemService(AudioManager::class.java))

    @Test
    fun `reapplying the focus policy leaves focus with the app that borrowed it`() = withPlayingPlayer { player ->
        val request = audioManager.lastAudioFocusRequest
        player.changeFocus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS, player.playbackSuppressionReason)

        PlayerManager.applyAudioFocusPolicyOnMainThread()
        player.settle()

        assertSame(request, audioManager.lastAudioFocusRequest)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS, player.playbackSuppressionReason)

        player.changeFocus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, player.playbackSuppressionReason)
    }

    @Test
    fun `reapplying the focus policy keeps playback quiet during a short prompt`() = withPlayingPlayer { player ->
        val request = audioManager.lastAudioFocusRequest
        player.changeFocus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        PlayerManager.applyAudioFocusPolicyOnMainThread()
        player.settle()

        assertSame(request, audioManager.lastAudioFocusRequest)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `reapplying the focus policy does not restart playback after another app took over`() =
        withPlayingPlayer { player ->
            val request = audioManager.lastAudioFocusRequest
            player.changeFocus(AudioManager.AUDIOFOCUS_LOSS)

            PlayerManager.applyAudioFocusPolicyOnMainThread()
            player.settle()

            assertSame(request, audioManager.lastAudioFocusRequest)
            assertFalse(player.playWhenReady)

            player.play()
            player.settle()
            assertNotSame(request, audioManager.lastAudioFocusRequest)
            assertTrue(player.playWhenReady)
        }

    @Test
    fun `turning mixed playback on lets a suppressed player continue`() = withPlayingPlayer { player ->
        player.changeFocus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)

        withMixedPlayback {
            PlayerManager.applyAudioFocusPolicyOnMainThread()
            player.settle()
            assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, player.playbackSuppressionReason)
            assertTrue(player.playWhenReady)
        }
    }

    @Test
    fun `turning mixed playback off stops other apps before the player takes focus`() = withPlayingPlayer { player ->
        Settings.System.putInt(application.contentResolver, "multi_sounds_play", 1)
        val guard = SystemMixedPlaybackGuard(application, PlayerManagerSystemMixedPlaybackPort)
        PlayerManager.runtimeSession.startSystemMixedPlaybackGuard(guard)
        try {
            withMixedPlayback {
                PlayerManager.applyAudioFocusPolicyOnMainThread()
                player.settle()
                guard.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            }
            val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            audioManager.setActivePlaybackConfigurationsFor(listOf(media, media))

            PlayerManager.applyAudioFocusPolicyOnMainThread()
            player.settle()

            val asked = audioManager.lastAbandonedAudioFocusRequest
            assertEquals(AudioAttributes.USAGE_UNKNOWN, asked.audioAttributes.usage)
            val held = audioManager.lastAudioFocusRequest.audioFocusRequest
            assertEquals(AudioAttributes.USAGE_MEDIA, held.audioAttributes.usage)
            assertTrue(player.playWhenReady)
        } finally {
            PlayerManager.runtimeSession.stopSystemMixedPlaybackGuard()
        }
    }

    @Test
    fun `resuming a paused song gives its focus back before other apps are asked to stop`() =
        withPlayingPlayer { player ->
            Settings.System.putInt(application.contentResolver, "multi_sounds_play", 1)
            val own = audioManager.lastAudioFocusRequest.audioFocusRequest
            player.pause()
            player.settle()
            assertNull("a paused player keeps its focus", audioManager.lastAbandonedAudioFocusRequest)

            val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            audioManager.setActivePlaybackConfigurationsFor(listOf(media))
            val real = PlayerManagerSystemMixedPlaybackPort
            var givenBack: AudioFocusRequest? = null
            val guard = SystemMixedPlaybackGuard(application, object : SystemMixedPlaybackPort by real {
                override fun runInPlayerOrder(action: () -> Unit) = real.runInPlayerOrder {
                    givenBack = audioManager.lastAbandonedAudioFocusRequest
                    action()
                }
            })
            guard.beforePlaybackStart(player.playWhenReady)
            PlayerManager.applyAudioFocusPolicyOnMainThread()
            player.play()
            player.settle()

            assertSame(own, givenBack)
            assertEquals(AudioAttributes.USAGE_UNKNOWN, audioManager.lastAbandonedAudioFocusRequest.audioAttributes.usage)
            val held = audioManager.lastAudioFocusRequest.audioFocusRequest
            assertEquals(AudioAttributes.USAGE_MEDIA, held.audioAttributes.usage)
            assertTrue(player.playWhenReady)
        }

    private fun withPlayingPlayer(block: (ExoPlayer) -> Unit) {
        PlayerTestEnvironment.install()
        FakeExoPlayer().installInto(PlayerManager, application) {
            val renderers = RenderersFactory { _, _, _, _, _ -> arrayOf<Renderer>(SilentRenderer()) }
            val player = ExoPlayer.Builder(application, renderers).build()
            try {
                PlayerManager.engine.installForTest(player = player)
                PlayerManager.applyAudioFocusPolicyOnMainThread()
                player.setMediaSource(SilenceMediaSource(60_000_000L))
                player.prepare()
                player.play()
                player.settle()
                assertNotNull(audioManager.lastAudioFocusRequest)
                block(player)
            } finally {
                player.release()
            }
        }
    }

    private fun withMixedPlayback(block: () -> Unit) {
        val previous = PlayerManager.playerPreferences.output
        PlayerManager.playerPreferences.updateOutput { it.copy(allowMixedPlaybackEnabled = true) }
        try {
            block()
        } finally {
            PlayerManager.playerPreferences.updateOutput { previous }
        }
    }

    private fun ExoPlayer.changeFocus(change: Int) {
        val listener = audioManager.lastAudioFocusRequest.listener
        Handler(playbackLooper).post { listener.onAudioFocusChange(change) }
        settle()
    }

    /** 播放线程处理完一条消息可能又给自己发消息，来回几趟才算稳定 */
    private fun ExoPlayer.settle() {
        repeat(SETTLE_ROUNDS) {
            val handled = CountDownLatch(1)
            Handler(playbackLooper).post(handled::countDown)
            check(handled.await(5, TimeUnit.SECONDS)) { "playback thread is stuck" }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class SilentRenderer : NoSampleRenderer() {
        override fun getName(): String = "SilentRenderer"
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
    }

    private companion object {
        const val SETTLE_ROUNDS = 5
    }
}
