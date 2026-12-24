package moe.ouom.neriplayer.data.local.playlist.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerFavoriteReconciliationTest {
    private val nothing = ServerFavoritePlan()

    private fun plan(
        local: Set<String>,
        remote: Set<String>,
        known: Set<String> = emptySet(),
        taps: Map<String, Boolean> = emptyMap(),
        held: Boolean = false
    ) = planServerFavorites(local, remote, ServerFavoriteRecord(known, taps, held))

    @Test
    fun `the first sync keeps the songs of both sides`() {
        assertEquals(nothing.copy(addLocal = setOf("server"), star = setOf("phone")),
            plan(local = setOf("phone", "both"), remote = setOf("server", "both")))
        assertEquals(nothing, plan(setOf("a"), setOf("a"), known = setOf("a")))
    }

    @Test
    fun `only a song the user took back loses its star`() {
        val known = setOf("taken back", "gone without a tap")
        assertEquals(nothing.copy(unstar = setOf("taken back")),
            plan(local = emptySet(), remote = known, known = known, taps = mapOf("taken back" to false)))
    }

    @Test
    fun `a song taken back is unstarred even when the server does not list it right now`() {
        assertEquals(nothing.copy(unstar = setOf("away")),
            plan(local = emptySet(), remote = emptySet(), known = setOf("away"), taps = mapOf("away" to false)))
        assertEquals(nothing.copy(unstar = setOf("new")),
            plan(local = emptySet(), remote = setOf("new"), taps = mapOf("new" to false)))
    }

    @Test
    fun `a song that left the server's list has to be asked about`() {
        assertEquals(nothing.copy(lost = setOf("a")), plan(setOf("a", "b"), setOf("b"), known = setOf("a", "b")))
    }

    @Test
    fun `a song liked again is starred again instead of being removed`() {
        assertEquals(nothing.copy(star = setOf("a")),
            plan(setOf("a", "b"), setOf("b"), known = setOf("a", "b"), taps = mapOf("a" to true)))
    }

    @Test
    fun `a tap that a later change has overtaken counts for nothing`() {
        assertEquals(nothing, plan(setOf("back"), setOf("back"), known = setOf("back"), taps = mapOf("back" to false)))
        assertEquals(nothing, plan(emptySet(), setOf("left"), known = setOf("left"), taps = mapOf("left" to true)))
    }

    @Test
    fun `losing most songs at once removes nothing and new songs still go both ways`() {
        val known = (1..10).map(Int::toString).toSet()
        assertEquals(nothing.copy(held = true), plan(known, setOf("1", "2", "3", "4"), known))
        assertEquals(nothing.copy(addLocal = setOf("server"), star = setOf("phone"), held = true),
            plan(known + "phone", setOf("server"), known))
        assertEquals(nothing.copy(lost = known - setOf("1", "2", "3", "4", "5")),
            plan(known, setOf("1", "2", "3", "4", "5"), known))
        assertEquals(nothing.copy(lost = setOf("a", "b")), plan(setOf("a", "b"), emptySet(), setOf("a", "b")))
    }

    @Test
    fun `more songs than can be asked about one by one are kept`() {
        val known = (1..200).map(Int::toString).toSet()
        assertEquals(20, plan(known, known - known.take(20).toSet(), known).lost.size)
        assertTrue(plan(known, known - known.take(21).toSet(), known).held)
    }

    @Test
    fun `songs that are no favorite here any more still count as lost on the server`() {
        // 一首已由云同步移除，服务器又少了三首里的另外两首
        assertTrue(plan(setOf("a", "b", "c", "d"), setOf("c", "d"), known = setOf("a", "b", "c", "d", "e")).held)
        val known = (1..100).map(Int::toString).toSet()
        assertTrue(plan(known, known - known.take(21).toSet(), known, taps = mapOf("1" to true)).held)
        // 用户自己取消的不算服务器少了
        assertEquals(nothing.copy(lost = setOf("d"), unstar = setOf("a", "b", "c")),
            plan(setOf("d", "e"), setOf("e"), known = setOf("a", "b", "c", "d", "e"), taps = listOf("a", "b", "c").associateWith { false }))
    }

    @Test
    fun `a song missing from both lists is asked about before it is forgotten`() {
        assertEquals(nothing.copy(lost = setOf("a")), plan(setOf("b"), setOf("b"), known = setOf("a", "b")))
        // 本机没有可以保护的歌，不用打扰用户
        val known = (1..30).map(Int::toString).toSet()
        assertEquals(nothing.copy(lost = known), plan(setOf("b"), setOf("b"), known = known + "b"))
    }

    @Test
    fun `a hold ends only when nothing is missing any more`() {
        val known = (1..10).map(Int::toString).toSet()
        assertEquals(nothing.copy(held = true), plan(known, known - "1", known, held = true))
        assertEquals(nothing, plan(known, known, known, held = true))
        // 缺的那首在本机已经没有了，或者用户重新点过喜欢，服务器都还是不完整
        assertEquals(nothing.copy(held = true), plan(known - "1", known - "1", known, held = true))
        assertEquals(nothing.copy(star = setOf("1"), held = true), plan(known, known - "1", known, taps = mapOf("1" to true), held = true))
        assertEquals(nothing.copy(unstar = setOf("1")), plan(known - "1", known - "1", known, taps = mapOf("1" to false), held = true))
    }
}
