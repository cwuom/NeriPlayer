package moe.ouom.neriplayer.data.local.playlist.favorites

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerFavoriteReconciliationTest {
    private val nothing = ServerFavoriteChanges(emptySet(), emptySet(), emptySet(), emptySet())

    @Test
    fun `the first sync keeps the songs of both sides`() {
        assertEquals(
            nothing.copy(addLocal = setOf("server"), addRemote = setOf("phone")),
            planServerFavoriteChanges(local = setOf("phone", "both"), remote = setOf("server", "both"), shared = emptySet())
        )
    }

    @Test
    fun `a song both sides had is removed from the other side`() {
        assertEquals(
            nothing.copy(removeLocal = setOf("unstarred"), removeRemote = setOf("unliked")),
            planServerFavoriteChanges(
                local = setOf("kept", "unstarred"), remote = setOf("kept", "unliked"),
                shared = setOf("kept", "unstarred", "unliked", "gone everywhere")
            )
        )
    }

    @Test
    fun `equal sides need no change and rejected songs are not sent again`() {
        assertEquals(nothing, planServerFavoriteChanges(setOf("a"), setOf("a"), emptySet()))
        assertEquals(nothing, planServerFavoriteChanges(setOf("a", "missing"), setOf("a"), setOf("a"), setOf("missing")))
    }

    @Test
    fun `losing most shared songs at once changes neither side`() {
        val shared = (1..10).map(Int::toString).toSet()
        val held = nothing.copy(held = true)
        assertEquals(held, planServerFavoriteChanges(local = shared, remote = emptySet(), shared = shared))
        assertEquals(held, planServerFavoriteChanges(local = emptySet(), remote = shared, shared = shared))
        assertEquals(held, planServerFavoriteChanges(local = shared, remote = setOf("1", "2", "3", "4"), shared = shared))
        assertEquals(held, planServerFavoriteChanges(local = setOf("a", "b", "c"), remote = emptySet(), shared = setOf("a", "b", "c")))
    }

    @Test
    fun `new songs still reach the other side while a loss is held`() {
        val shared = (1..10).map(Int::toString).toSet()
        assertEquals(nothing.copy(addLocal = setOf("server"), addRemote = setOf("phone"), held = true),
            planServerFavoriteChanges(local = shared + "phone", remote = setOf("server"), shared = shared))
    }

    @Test
    fun `losing up to half or one or two songs is an ordinary change`() {
        val shared = (1..10).map(Int::toString).toSet()
        val half = setOf("1", "2", "3", "4", "5")
        assertEquals(nothing.copy(removeLocal = shared - half), planServerFavoriteChanges(shared, half, shared))
        assertEquals(nothing.copy(removeRemote = shared - half), planServerFavoriteChanges(half, shared, shared))
        assertEquals(nothing.copy(removeLocal = setOf("a", "b")), planServerFavoriteChanges(setOf("a", "b"), emptySet(), setOf("a", "b")))
    }

    @Test
    fun `more songs than can be checked one by one are held as well`() {
        val shared = (1..200).map(Int::toString).toSet()
        val gone = shared.take(51).toSet()
        assertEquals(nothing.copy(held = true), planServerFavoriteChanges(shared, shared - gone, shared))
        assertEquals(nothing.copy(removeLocal = gone - "1"), planServerFavoriteChanges(shared, shared - gone, shared, unavailable = setOf("1")))
        assertEquals(nothing.copy(removeRemote = gone), planServerFavoriteChanges(shared - gone, shared, shared))
    }
}
