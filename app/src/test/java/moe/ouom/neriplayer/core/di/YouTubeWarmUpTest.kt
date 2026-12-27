package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeWarmUpTest {
    private val accepted = MutableStateFlow<Boolean?>(true)
    private val completed = MutableStateFlow<Boolean?>(true)
    private val visible = MutableStateFlow(true)
    private val listens = MutableStateFlow(true)
    private val warmUp = YouTubeWarmUp()

    @Test
    fun `nothing connects before the privacy notice and the setup are done`() = runTest {
        accepted.value = null
        completed.value = null
        warmUp.onSearch()
        val needed = awaitNeeded()

        for ((acceptedNow, completedNow) in listOf(false to false, false to true, null to true, true to false)) {
            accepted.value = acceptedNow
            completed.value = completedNow
            advanceTimeBy(60_000)
            assertFalse("accepted=$acceptedNow completed=$completedNow", needed.isCompleted)
        }

        completed.value = true
        runCurrent()
        assertTrue(needed.isCompleted)
    }

    @Test
    fun `someone who listens to youtube is served a few seconds after opening the app`() = runTest {
        visible.value = false
        val needed = awaitNeeded()
        advanceTimeBy(60_000)
        assertFalse("still in the background", needed.isCompleted)

        visible.value = true
        advanceTimeBy(4_000)
        assertFalse("the first page is still loading", needed.isCompleted)
        advanceTimeBy(2_000)
        assertTrue(needed.isCompleted)
    }

    @Test
    fun `leaving the app early starts the wait again`() = runTest {
        val needed = awaitNeeded()
        advanceTimeBy(4_000)
        visible.value = false
        advanceTimeBy(60_000)
        assertFalse("the app is in the background", needed.isCompleted)

        visible.value = true
        advanceTimeBy(4_000)
        assertFalse(needed.isCompleted)
        advanceTimeBy(2_000)
        assertTrue(needed.isCompleted)
    }

    @Test
    fun `everyone else waits for the first youtube search`() = runTest {
        listens.value = false
        val needed = awaitNeeded()
        advanceTimeBy(600_000)
        assertFalse(needed.isCompleted)

        warmUp.onSearch()
        runCurrent()
        assertTrue(needed.isCompleted)
    }

    @Test
    fun `only signing in or out counts as a change of account`() {
        val signedOut = YouTubeAuthBundle()
        val visitor = YouTubeAuthBundle(cookies = mapOf("VISITOR_INFO1_LIVE" to "a", "PREF" to "f6=8"))
        val signedIn = YouTubeAuthBundle(cookies = mapOf("SAPISID" to "cookie"), xGoogAuthUser = "0")

        assertEquals(signedOut.toWarmUpKey(), visitor.toWarmUpKey())
        assertNotEquals(visitor.toWarmUpKey(), signedIn.toWarmUpKey())
        assertNotEquals(signedIn.toWarmUpKey(), signedIn.copy(xGoogAuthUser = "1").toWarmUpKey())
    }

    private fun TestScope.awaitNeeded(): Deferred<Unit> = async(start = CoroutineStart.UNDISPATCHED) {
        warmUp.awaitNeeded(accepted, completed, visible, listens)
    }
}
