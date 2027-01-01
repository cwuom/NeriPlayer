package moe.ouom.neriplayer.data.sync.policy

import org.junit.Assert.assertEquals
import org.junit.Test

/** 大写的留在本机，小写的会同步 */
class KeepingFollowersTest {
    private fun merge(merged: String, current: String): String =
        merged.toList().keepingFollowers(current.toList(), { it.isUpperCase() }) { it }.joinToString("")

    @Test
    fun `items of this device stay behind the item they followed`() {
        assertEquals("AbBCda", merge(merged = "bda", current = "AbBCd"))
        assertEquals("AcaBb", merge(merged = "cab", current = "AaBbc"))
    }

    @Test
    fun `an item whose neighbour is gone moves to the one before it`() {
        assertEquals("aBc", merge(merged = "ac", current = "abBc"))
        assertEquals("Bc", merge(merged = "c", current = "bBc"))
        assertEquals("AB", merge(merged = "", current = "AbB"))
    }

    @Test
    fun `nothing changes without items of this device`() {
        assertEquals("cab", merge(merged = "cab", current = "abd"))
        assertEquals("ab", merge(merged = "ab", current = ""))
    }
}
