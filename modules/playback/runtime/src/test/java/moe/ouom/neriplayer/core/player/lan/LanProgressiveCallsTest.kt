package moe.ouom.neriplayer.core.player.lan

import okhttp3.Call
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.*

class LanProgressiveCallsTest {
    @Test fun aRequestCompletingBetweenSizeAndIterationDoesNotBreakASeek() {
        val active = object : AbstractMutableSet<Call>() {
            override val size: Int get() = 1
            override fun iterator(): MutableIterator<Call> = mutableListOf<Call>().iterator()
            override fun add(element: Call): Boolean = error("not used")
        }
        val calls = callsWith(active)
        var updated = false

        calls.replaceLoading { updated = true }

        assertTrue("the new position must still reach the player after the last request completes", updated)
    }

    @Test fun replacingLoadingCancelsOnlyRequestsThatPredateThePlayerCommand() {
        val old = mock(Call::class.java)
        val fresh = mock(Call::class.java)
        val active = mutableSetOf(old)
        val calls = callsWith(active)

        calls.replaceLoading { active.add(fresh) }

        verify(old).cancel()
        verify(fresh, never()).cancel()
    }

    private fun callsWith(active: MutableSet<Call>): LanProgressiveCalls {
        val calls = LanProgressiveCalls(Call.Factory { error("no network request is required") })
        LanProgressiveCalls::class.java.getDeclaredField("active").apply { isAccessible = true }.set(calls, active)
        return calls
    }
}
