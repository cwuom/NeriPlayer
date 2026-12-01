package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanPlayback
import moe.ouom.neriplayer.data.model.lan.LanRoom
import moe.ouom.neriplayer.data.model.lan.LanSessionState
import org.junit.Assert.assertEquals
import org.junit.Test

class LanLocalPlaybackIntentTest {
    @Test fun anotherTapCancelsTheLocalPlayIntentBeforeTheRoomReplyArrives() {
        val state = LanSessionState(room = LanRoom("room", "Room"), pendingPlayback = true)
        assertEquals("PAUSE", LanSessionManager.playPauseIntent(state))
    }

    @Test fun anotherTapCanResumeWhileThePreviousPauseIsStillInFlight() {
        val state = LanSessionState(room = LanRoom("room", "Room", playback = LanPlayback(playing = true)),
            pendingPlayback = false)
        assertEquals("PLAY_PAUSE", LanSessionManager.playPauseIntent(state))
    }
}
