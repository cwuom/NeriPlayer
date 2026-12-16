package moe.ouom.neriplayer.core.player.service.car

import android.content.Intent
import android.media.session.MediaSession
import android.os.Bundle
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media3.common.Player
import moe.ouom.neriplayer.core.player.service.PlaybackServicePlayerHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CompatMediaSessionCallbackTest {
    private val delegate = RecordingCallback()
    private val callback = CompatMediaSessionCallback(delegate)

    @Test
    fun `every control supported by the player still reaches the original callback`() {
        callback.onPlay()
        callback.onPause()
        callback.onStop()
        callback.onSkipToNext()
        callback.onSkipToPrevious()
        callback.onSkipToQueueItem(7L)
        callback.onSeekTo(500L)
        callback.onPlayFromMediaId("id", null)
        callback.onPlayFromSearch("query", null)
        callback.onPrepare()
        callback.onPrepareFromMediaId("id", null)
        callback.onPrepareFromSearch("query", null)
        callback.onCustomAction("action", null)

        assertEquals(
            listOf(
                "play", "pause", "stop", "next", "previous", "queue:7", "seek:500", "playId:id", "playSearch:query",
                "prepare", "prepareId:id", "prepareSearch:query", "custom:action",
            ),
            delegate.calls,
        )
    }

    @Test
    fun `media buttons report whether the original callback handled them`() {
        delegate.handlesMediaButtons = true
        assertTrue(callback.onMediaButtonEvent(Intent(Intent.ACTION_MEDIA_BUTTON)))

        delegate.handlesMediaButtons = false
        assertFalse(callback.onMediaButtonEvent(Intent(Intent.ACTION_MEDIA_BUTTON)))
    }

    @Test
    fun `explicit modes arrive as player values and unknown ones are ignored`() {
        listOf(
            PlaybackStateCompat.SHUFFLE_MODE_ALL,
            PlaybackStateCompat.SHUFFLE_MODE_GROUP,
            PlaybackStateCompat.SHUFFLE_MODE_NONE,
            PlaybackStateCompat.SHUFFLE_MODE_INVALID,
            99,
        ).forEach(callback::onSetShuffleMode)
        listOf(
            PlaybackStateCompat.REPEAT_MODE_ONE,
            PlaybackStateCompat.REPEAT_MODE_ALL,
            PlaybackStateCompat.REPEAT_MODE_GROUP,
            PlaybackStateCompat.REPEAT_MODE_NONE,
            PlaybackStateCompat.REPEAT_MODE_INVALID,
            99,
        ).forEach(callback::onSetRepeatMode)

        assertEquals(
            listOf(
                "shuffle:true", "shuffle:true", "shuffle:false",
                "repeat:${Player.REPEAT_MODE_ONE}", "repeat:${Player.REPEAT_MODE_ALL}",
                "repeat:${Player.REPEAT_MODE_ALL}", "repeat:${Player.REPEAT_MODE_OFF}",
            ),
            delegate.calls,
        )
    }

    @Test
    fun `a callback without playback modes ignores them`() {
        val plain = CompatMediaSessionCallback(object : MediaSession.Callback() {})

        plain.onSetShuffleMode(PlaybackStateCompat.SHUFFLE_MODE_ALL)
        plain.onSetRepeatMode(PlaybackStateCompat.REPEAT_MODE_ALL)
    }

    @Test
    fun `published modes read back as the same player values`() {
        for (enabled in listOf(true, false)) {
            assertEquals(enabled, shuffleEnabledFromSession(sessionShuffleMode(enabled)))
        }
        for (mode in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL)) {
            assertEquals(mode, playerRepeatModeFromSession(sessionRepeatMode(mode)))
        }
    }

    @Test
    fun `explicit commands set the requested value on the player`() {
        val player = mock(PlaybackServicePlayerHost::class.java)

        CarPlaybackModeCommand.SetShuffle(false).applyTo(player)
        CarPlaybackModeCommand.SetRepeat(Player.REPEAT_MODE_ONE).applyTo(player)
        CarPlaybackModeCommand.CycleRepeat.applyTo(player)

        verify(player).setShuffle(false)
        verify(player).setRepeatMode(Player.REPEAT_MODE_ONE)
        verify(player).cycleRepeatMode()
        assertNull(CarPlaybackModeCommand.fromCustomAction("other"))
    }

    private class RecordingCallback : MediaSession.Callback(), SessionPlaybackModeCallback {
        val calls = mutableListOf<String>()
        var handlesMediaButtons = false

        override fun onMediaButtonEvent(mediaButtonIntent: Intent) = handlesMediaButtons
        override fun onPlay() { calls += "play" }
        override fun onPause() { calls += "pause" }
        override fun onStop() { calls += "stop" }
        override fun onSkipToNext() { calls += "next" }
        override fun onSkipToPrevious() { calls += "previous" }
        override fun onSkipToQueueItem(id: Long) { calls += "queue:$id" }
        override fun onSeekTo(pos: Long) { calls += "seek:$pos" }
        override fun onPlayFromMediaId(mediaId: String, extras: Bundle?) { calls += "playId:$mediaId" }
        override fun onPlayFromSearch(query: String, extras: Bundle?) { calls += "playSearch:$query" }
        override fun onPrepare() { calls += "prepare" }
        override fun onPrepareFromMediaId(mediaId: String, extras: Bundle?) { calls += "prepareId:$mediaId" }
        override fun onPrepareFromSearch(query: String, extras: Bundle?) { calls += "prepareSearch:$query" }
        override fun onCustomAction(action: String, extras: Bundle?) { calls += "custom:$action" }
        override fun onSetShuffleEnabled(enabled: Boolean) { calls += "shuffle:$enabled" }
        override fun onSetPlayerRepeatMode(repeatMode: Int) { calls += "repeat:$repeatMode" }
    }
}
