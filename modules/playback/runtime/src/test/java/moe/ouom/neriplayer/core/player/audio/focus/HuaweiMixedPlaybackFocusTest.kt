@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.audio.focus

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowBuild
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** #1413：华为上开着混音，应用不申请焦点就没有声音；用真实的 ExoPlayer 检查起播和切换开关 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 36], manifest = Config.NONE)
class HuaweiMixedPlaybackFocusTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val audio: ShadowAudioManager = shadowOf(application.getSystemService(AudioManager::class.java))

    @Test
    fun `a Huawei phone gets audio focus before mixed playback starts`() = withPlayer("HUAWEI") { player ->
        start(player)

        val request = checkNotNull(audio.lastAudioFocusRequest).audioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, request.focusGain)
        assertEquals(AudioAttributes.USAGE_MEDIA, request.audioAttributes.usage)
        // 不这样写，提示音响起时系统会自己压低音乐，别的应用出声时还会先把音乐淡出
        assertTrue(request.willPauseWhenDucked())
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `an Honor phone is treated the same`() = withPlayer("HONOR") { player ->
        start(player)
        assertNotNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `other brands still take no focus for mixed playback`() = withPlayer("Google") { player ->
        start(player)
        assertNull(audio.lastAudioFocusRequest)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `an app that already plays is not stopped`() = withPlayer("HUAWEI") { player ->
        sounds(AudioAttributes.USAGE_MEDIA)
        start(player)
        assertNull(audio.lastAudioFocusRequest)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `a notification sound does not keep the music silent`() = withPlayer("HUAWEI") { player ->
        sounds(AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        start(player)
        assertNotNull(audio.lastAudioFocusRequest)
    }

    @Test
    fun `the music keeps playing when another app takes focus`() = withPlayer("HUAWEI") { player ->
        start(player)
        listOf(
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS
        ).forEach { change ->
            otherAppTakesFocus(change)
            player.settle()
            assertTrue("change=$change", player.playWhenReady)
            assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, player.playbackSuppressionReason)
            assertEquals(1f, player.volume, 0f)
        }
    }

    @Test
    fun `focus is asked for once and again only after it was lost for good`() = withPlayer("HUAWEI") { player ->
        start(player)
        val first = audio.lastAudioFocusRequest
        otherAppTakesFocus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        restart(player)
        assertSame(first, audio.lastAudioFocusRequest)

        otherAppTakesFocus(AudioManager.AUDIOFOCUS_LOSS)
        restart(player)
        assertNotSame(first, audio.lastAudioFocusRequest)
    }

    @Test
    fun `a refused request is tried again with the next song`() = withPlayer("HUAWEI") { player ->
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        start(player)
        val refused = audio.lastAudioFocusRequest

        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        restart(player)
        assertNotSame(refused, audio.lastAudioFocusRequest)
    }

    @Test
    fun `mixed playback turned on while the music plays keeps the focus`() = withPlayer("HUAWEI", mixed = false) { player ->
        start(player)
        val fromPlayer = audio.lastAudioFocusRequest.audioFocusRequest
        sounds(AudioAttributes.USAGE_MEDIA)

        setMixed(true)
        player.settle()

        assertSame(fromPlayer, audio.lastAbandonedAudioFocusRequest)
        assertNotSame(fromPlayer, audio.lastAudioFocusRequest.audioFocusRequest)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `mixed playback turned off gives the focus to the player`() = withPlayer("HUAWEI") { player ->
        start(player)
        val own = audio.lastAudioFocusRequest.audioFocusRequest

        setMixed(false)
        player.settle()

        assertSame(own, audio.lastAbandonedAudioFocusRequest)
        assertNotSame(own, audio.lastAudioFocusRequest.audioFocusRequest)
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `opening the app takes no focus while nothing plays`() = withPlayer("HUAWEI") { player ->
        player.settle()
        assertNull(audio.lastAudioFocusRequest)
    }

    private fun start(player: ExoPlayer) {
        PlayerManager.managedStart.startPlayerPlaybackWithFade(PlaybackStartPlan(false, 0L, 1f))
        player.settle()
    }

    private fun restart(player: ExoPlayer) {
        player.pause()
        start(player)
    }

    private fun sounds(vararg usages: Int) = audio.setActivePlaybackConfigurationsFor(
        usages.map { AudioAttributes.Builder().setUsage(it).build() }
    )

    private fun otherAppTakesFocus(change: Int) {
        audio.lastAudioFocusRequest.listener.onAudioFocusChange(change)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun setMixed(enabled: Boolean) {
        PlayerManager.playerPreferences.updateOutput { it.copy(allowMixedPlaybackEnabled = enabled) }
        PlayerManager.applyAudioFocusPolicyOnMainThread()
    }

    private fun withPlayer(manufacturer: String, mixed: Boolean = true, block: (ExoPlayer) -> Unit) {
        ShadowBuild.setManufacturer(manufacturer)
        ShadowBuild.setBrand(manufacturer)
        PlayerTestEnvironment.install()
        val previous = PlayerManager.playerPreferences.output
        FakeExoPlayer().installInto(PlayerManager, application) {
            val renderers = RenderersFactory { _, _, _, _, _ -> arrayOf<Renderer>(SilentRenderer()) }
            val player = ExoPlayer.Builder(application, renderers).build()
            try {
                PlayerManager.engine.installForTest(player = player)
                setMixed(mixed)
                player.setMediaSource(SilenceMediaSource(60_000_000L))
                player.prepare()
                player.settle()
                block(player)
            } finally {
                setMixed(false)
                player.release()
                PlayerManager.playerPreferences.updateOutput { previous }
            }
        }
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
