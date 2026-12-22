package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupNavigatorTest {
    private var now = 10_000L
    private val sequence = mutableStateOf(startupStepsFor(tabletLandscape = false))
    private val consented = mutableStateOf(true)
    private val navigator = StartupNavigator(mutableStateOf(StartupStep.Language), sequence, consented) { now }

    @Test
    fun `it walks through the steps and back`() {
        assertFalse(navigator.canGoBack)
        navigator.goTo(navigator.following)
        assertEquals(StartupStep.Style, navigator.current)

        navigator.back()
        navigator.back()

        assertEquals(StartupStep.Language, navigator.current)
    }

    @Test
    fun `nothing behind the privacy notice opens before it is accepted`() {
        consented.value = false
        navigator.goTo(StartupStep.Ai)
        assertEquals(StartupStep.Language, navigator.current)

        consented.value = true
        navigator.goTo(StartupStep.Ai)

        assertEquals(StartupStep.Ai, navigator.current)
    }

    @Test
    fun `a double tap does not jump over a step`() {
        navigator.goTo(StartupStep.Style)
        assertFalse(navigator.acceptsTaps)

        now += STARTUP_STEP_TAP_GUARD_MILLIS

        assertTrue(navigator.acceptsTaps)
    }

    @Test
    fun `turning a tablet keeps the merged step after turning back`() {
        navigator.goTo(StartupStep.Lyrics)
        sequence.value = startupStepsFor(tabletLandscape = true)
        assertEquals(StartupStep.PlaybackControls, navigator.current)

        navigator.settle()
        sequence.value = startupStepsFor(tabletLandscape = false)

        assertEquals(StartupStep.PlaybackControls, navigator.current)
    }

    @Test
    fun `no step changes while entering the app unless saving failed`() {
        navigator.goTo(StartupStep.LearningGuide)
        navigator.celebrate(Offset(1f, 2f))
        navigator.back()
        assertEquals(StartupStep.LearningGuide, navigator.current)
        assertEquals(Offset(1f, 2f), navigator.celebrationOrigin)

        navigator.stopCelebrating()
        assertNull(navigator.celebrationOrigin)
        navigator.back()

        assertEquals(StartupStep.BackupRestore, navigator.current)
    }
}
