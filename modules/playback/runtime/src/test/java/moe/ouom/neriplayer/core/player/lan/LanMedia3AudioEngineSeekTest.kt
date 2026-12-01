@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.player.lan.timing.LanRoomOutputTiming
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanMedia3AudioEngineSeekTest {
    @Test fun rejectsNonzeroSeekWithoutDiscardingAnUnseekablePreroll() {
        val player = mock(ExoPlayer::class.java)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        `when`(player.isCurrentMediaItemSeekable).thenReturn(false)
        mockConstruction(ExoPlayer.Builder::class.java, withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(player)
        }.use {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, {}, {})
            try {
                val timing = LanMedia3AudioEngine::class.java.getDeclaredField("timing")
                    .apply { isAccessible = true }.get(audio) as LanRoomOutputTiming
                LanMedia3AudioEngine::class.java.getDeclaredField("prerollOutputUsed")
                    .apply { isAccessible = true }.setBoolean(audio, true)
                timing.hardware.bindOutput()
                assertTrue(timing.hardware.armPreroll(0))

                assertFalse(audio.seek(1_000))
                assertTrue(timing.hardware.prerollValid(0))
            } finally {
                audio.release()
            }
        }
    }
}
