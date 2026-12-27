package moe.ouom.neriplayer.ui.bigscreen.collection

import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigPodcastMoreTest {
    private val called = mutableListOf<String>()

    private fun more(state: PodcastListState<String>, offline: Boolean = false) =
        bigPodcastMore(state, offline, { called += "more" }, { called += "retry" })

    /** 没取到时播客列表会说没有下一页，重试那一行不能跟着消失 */
    @Test
    fun aPageThatFailedCanBeTriedAgain() {
        val failed = more(PodcastListState(listOf("one"), hasMore = false, error = UiText.Literal("offline")))
        assertTrue(failed.available)
        failed.load()
        assertEquals(listOf("retry"), called)
        assertTrue("the row stays while it is being tried again", more(PodcastListState(listOf("one"), loading = true)).available)
    }

    @Test
    fun nextPagesLoadUntilTheEnd() {
        more(PodcastListState(listOf("one"), hasMore = true)).load()
        assertEquals(listOf("more"), called)
        assertFalse(more(PodcastListState(listOf("one"))).available)
        assertFalse(more(PodcastListState(listOf("one"), hasMore = true), offline = true).available)
    }
}
