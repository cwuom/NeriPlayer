package moe.ouom.neriplayer.data.local.playlist.favorites

import org.junit.Assert.assertEquals
import org.junit.Test

class NeteaseFavoriteReconciliationTest {
    @Test
    fun `initial divergence merges items without removals`() {
        val plan = planNeteaseFavoriteChanges(
            local = setOf(1L, 2L),
            remote = setOf(2L, 3L),
            previouslyShared = emptySet()
        )

        assertEquals(setOf(3L), plan.addLocal)
        assertEquals(emptySet<Long>(), plan.removeLocal)
        assertEquals(setOf(1L), plan.addRemote)
        assertEquals(emptySet<Long>(), plan.removeRemote)
    }

    @Test
    fun `later sync removes previously shared deletions and merges new items`() {
        val plan = planNeteaseFavoriteChanges(
            local = setOf(10L, 30L),
            remote = setOf(20L, 40L),
            previouslyShared = setOf(10L, 20L)
        )

        assertEquals(setOf(40L), plan.addLocal)
        assertEquals(setOf(10L), plan.removeLocal)
        assertEquals(setOf(30L), plan.addRemote)
        assertEquals(setOf(20L), plan.removeRemote)
    }
}
