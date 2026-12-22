package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupConsentTest {
    private val accepted = mutableStateOf(false)
    private val countdown = mutableIntStateOf(0)
    private var asked = 0

    @Test
    fun `it cannot be accepted before the countdown ends`() = runTest {
        val consent = consent()
        countdown.intValue = 2

        consent.agree()

        assertFalse(consent.canAgree)
        assertEquals(0, asked)
        assertFalse(consent.waiting)
    }

    @Test
    fun `a second tap while the answer is being saved does nothing`() = runTest {
        val consent = consent()
        consent.agree()
        consent.agree()

        assertEquals(1, asked)
        assertTrue(consent.waiting)
        assertFalse("not saved yet", consent.takeAnswer())
    }

    @Test
    fun `the answer is handed over once`() = runTest {
        val consent = consent()
        consent.agree()
        accepted.value = true

        assertTrue(consent.takeAnswer())
        assertFalse(consent.takeAnswer())
        assertNull(consent.progress)
    }

    @Test
    fun `agreeing in the full text closes it before the answer is saved`() = runTest {
        val consent = consent()
        consent.openPolicy()

        consent.agree()

        assertFalse(consent.policyOpen)
        assertFalse("the entry card leaves with the page", consent.collapsesToEntry)
        assertEquals(0, asked)
        advanceUntilIdle()
        assertEquals(1, asked)
    }

    private fun TestScope.consent() =
        StartupConsent(this, accepted, countdown, mutableStateOf(false), mutableStateOf({ asked += 1 }))
}
