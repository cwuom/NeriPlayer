package moe.ouom.neriplayer.core.player.policy.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackServiceRestartPolicyTest {
    @Test
    fun `paused queue remains sticky until the configured idle shutdown`() {
        assertTrue(
            resolveShouldKeepSticky(
                hasResumableQueue = true,
                foregroundPlaybackRequired = false,
            )
        )
    }

    @Test
    fun `foreground playback and listen together remain sticky`() {
        assertTrue(resolveShouldKeepSticky(foregroundPlaybackRequired = true))
        assertTrue(resolveShouldKeepSticky(listenTogetherSessionActive = true))
    }

    @Test
    fun `unready or empty service does not remain sticky`() {
        assertFalse(resolveShouldKeepSticky(playerRuntimeReady = false))
        assertFalse(resolveShouldKeepSticky(hasPlaybackSurfaceContent = false))
    }

    @Test
    fun `foreground promotion failure preserves runtime while engine is playing`() {
        assertTrue(
            shouldPreservePlayerRuntimeOnForegroundPromotionFailure(
                enginePlaying = true,
                playbackControlPlaying = false,
            )
        )
    }

    @Test
    fun `foreground promotion failure preserves runtime when playback is intended`() {
        assertTrue(
            shouldPreservePlayerRuntimeOnForegroundPromotionFailure(
                enginePlaying = false,
                playbackControlPlaying = true,
            )
        )
    }

    @Test
    fun `foreground promotion failure releases runtime only when idle`() {
        assertFalse(
            shouldPreservePlayerRuntimeOnForegroundPromotionFailure(
                enginePlaying = false,
                playbackControlPlaying = false,
            )
        )
    }

    @Test
    fun `foreground promotion rejection preserves paused runtime owned by a cold browser binding`() {
        assertTrue(
            shouldPreservePlayerRuntimeOnForegroundPromotionFailure(
                enginePlaying = false,
                playbackControlPlaying = false,
                keepPausedRuntime = true,
            )
        )
    }

    @Test
    fun `foreground promotion rejection still releases idle runtime without a browser binding`() {
        assertFalse(
            shouldPreservePlayerRuntimeOnForegroundPromotionFailure(
                enginePlaying = false,
                playbackControlPlaying = false,
                keepPausedRuntime = false,
            )
        )
    }

    @Test
    fun `system restart stays sticky while runtime initializes`() {
        assertTrue(
            shouldUseStickyStartModeWhilePlayerRuntimeInitializes(
                hasExplicitAction = false
            )
        )
        assertFalse(
            shouldUseStickyStartModeWhilePlayerRuntimeInitializes(
                hasExplicitAction = true
            )
        )
    }

    @Test
    fun `media button is never redelivered after a process restart`() {
        assertTrue(
            shouldUseStickyStartModeWhilePlayerRuntimeInitializes(
                hasExplicitAction = true,
                isMediaButton = true,
            )
        )
    }

    private fun resolveShouldKeepSticky(
        playerRuntimeReady: Boolean = true,
        hasPlaybackSurfaceContent: Boolean = true,
        hasResumableQueue: Boolean = false,
        foregroundPlaybackRequired: Boolean = false,
        listenTogetherSessionActive: Boolean = false,
    ): Boolean {
        return shouldKeepPlaybackServiceSticky(
            playerRuntimeReady = playerRuntimeReady,
            hasPlaybackSurfaceContent = hasPlaybackSurfaceContent,
            hasResumableQueue = hasResumableQueue,
            foregroundPlaybackRequired = foregroundPlaybackRequired,
            listenTogetherSessionActive = listenTogetherSessionActive,
        )
    }
}
