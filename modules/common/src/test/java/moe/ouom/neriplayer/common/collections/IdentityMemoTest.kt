package moe.ouom.neriplayer.common.collections

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class IdentityMemoTest {
    private class Item(val name: String)

    private val computed = mutableListOf<String>()
    private val memo = IdentityMemo<Item, String> { item ->
        computed += item.name
        item.name.uppercase()
    }
    private val a = Item("a")
    private val b = Item("b")
    private val c = Item("c")

    @Test
    fun `only new items are computed and the results follow the order of the list`() {
        assertEquals(listOf("A", "B"), memo.mapEach(listOf(a, b)))
        assertEquals(listOf("C", "B", "A"), memo.mapEach(listOf(c, b, a)))
        assertEquals(listOf("a", "b", "c"), computed)
    }

    @Test
    fun `a copied list with the same items returns the same results`() {
        val first = memo.mapEach(listOf(a, b))
        assertSame(first, memo.mapEach(arrayListOf(a, b)))
        assertNotSame(first, memo.mapEach(listOf(b, a)))
    }

    @Test
    fun `editing the caller's list in place is noticed`() {
        val items = mutableListOf(a, b)
        memo.mapEach(items)
        items[1] = c
        assertEquals(listOf("A", "C"), memo.mapEach(items))
    }

    @Test
    fun `items that left the list are forgotten`() {
        memo.mapEach(listOf(a, b))
        memo.mapEach(listOf(a))
        computed.clear()
        assertEquals(listOf("A", "B", "B"), memo.mapEach(listOf(a, b, b)))
        assertEquals(listOf("b"), computed)
        assertEquals(emptyList<String>(), memo.mapEach(emptyList()))
    }
}
