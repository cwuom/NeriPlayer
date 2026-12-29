package moe.ouom.neriplayer.ui.screen.playlist

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistSelectionOrderTest {
    private val library = listOf("beta", "alpha", "alphabet", "gamma")

    private fun taken(displayed: List<String>, selected: Set<String>) = selectedInPageOrder(displayed, library, selected) { it }

    @Test
    fun `songs ticked in search results are taken in the order the results are shown`() {
        assertEquals(listOf("alphabet", "alpha"), taken(displayed = listOf("alphabet", "alpha"), selected = setOf("alpha", "alphabet")))
    }

    @Test
    fun `a song ticked before the search is still taken after the ones on screen`() {
        assertEquals(listOf("alpha", "beta"), taken(displayed = listOf("alpha", "alphabet"), selected = setOf("beta", "alpha")))
    }

    @Test
    fun `without a search the songs keep the order of the list and not of the ticks`() {
        assertEquals(listOf("beta", "gamma"), taken(displayed = library, selected = linkedSetOf("gamma", "beta")))
        assertEquals(emptyList<String>(), taken(displayed = library, selected = emptySet()))
    }
}
