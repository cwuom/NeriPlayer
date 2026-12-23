package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ModAllowanceTest {
    private var now = 0L
    private val allowance = ModAllowance(600) { now }

    private fun refusal(count: Int) = assertThrows(IOException::class.java) { allowance.take(count, "lookups") }.message

    @Test
    fun whatWasUsedComesBackOverTime() {
        allowance.take(600, "lookups")
        assertEquals("too many lookups within an hour, try again in 10 min", refusal(100))
        now += 5 * 60_000L
        assertEquals("a refused request costs nothing", "too many lookups within an hour, try again in 5 min", refusal(100))
        now += 5 * 60_000L
        allowance.take(100, "lookups")
        assertEquals("too many lookups within an hour, try again in 1 min", refusal(1))
    }

    @Test
    fun aLongPauseDoesNotSaveUpMore() {
        now += 48 * 60 * 60_000L
        allowance.take(600, "lookups")
        refusal(1)
        now -= 60_000L
        assertEquals("a clock set back gives nothing", "too many lookups within an hour, try again in 1 min", refusal(1))
    }
}
