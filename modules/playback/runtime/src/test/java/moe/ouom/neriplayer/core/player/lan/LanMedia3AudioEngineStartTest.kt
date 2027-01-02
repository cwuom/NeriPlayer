@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanMedia3AudioEngineStartTest {
    @Test fun everyStartIsAnnouncedBeforeThePlayerMakesSound() {
        val player = mock(ExoPlayer::class.java)
        val beforeStart = mock(Runnable::class.java)
        mockConstruction(ExoPlayer.Builder::class.java, withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(player)
        }.use {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, {}, {}, beforeStart = beforeStart::run)
            try {
                repeat(2) { audio.play() }

                inOrder(beforeStart, player).run {
                    repeat(2) {
                        verify(beforeStart).run()
                        verify(player).play()
                    }
                }
            } finally {
                audio.release()
            }
        }
    }
}
