@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanMedia3AudioEngineStartTest {
    private fun interface FocusKeeper {
        fun ask(ownSounds: Int)
    }

    private val player = mock(ExoPlayer::class.java)
    private val keeper = mock(FocusKeeper::class.java)

    @Test fun everyStartAsksForFocusBeforeThePlayerMakesSound() = withEngine(handlesFocus = false) { audio ->
        repeat(2) { audio.play() }

        inOrder(keeper, player).run {
            repeat(2) {
                verify(keeper).ask(0)
                verify(player).play()
            }
        }
    }

    @Test fun aPlayerThatHandlesFocusItselfIsNotPushedAside() = withEngine(handlesFocus = true) { audio ->
        audio.play()
        verify(player).play()
        verifyNoInteractions(keeper)
    }

    @Test fun mixedPlaybackTurnedOnInTheRoomTakesOverAfterThePlayerLetsGo() = withEngine(handlesFocus = true) { audio ->
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.isPlaying).thenReturn(true)

        audio.setHandlesAudioFocus(false)

        inOrder(keeper, player).run {
            verify(player).setAudioAttributes(AudioAttributes.DEFAULT, false)
            verify(keeper).ask(1)
        }
    }

    @Test fun mixedPlaybackTurnedOffInTheRoomGivesFocusToThePlayer() = withEngine(handlesFocus = false) { audio ->
        `when`(player.playWhenReady).thenReturn(true)

        repeat(2) { audio.setHandlesAudioFocus(true) }

        verify(player).setAudioAttributes(AudioAttributes.DEFAULT, true)
        verifyNoInteractions(keeper)
    }

    private fun withEngine(handlesFocus: Boolean, block: (LanMedia3AudioEngine) -> Unit) {
        mockConstruction(ExoPlayer.Builder::class.java, withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(player)
        }.use {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val audio = LanMedia3AudioEngine(context, handlesFocus, { _, _, _ -> }, {}, {}, {},
                holdFocus = { ownSounds, _ -> keeper.ask(ownSounds) })
            try {
                block(audio)
            } finally {
                audio.release()
            }
        }
    }
}
