package moe.ouom.neriplayer.core.player.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpareDownloadSourceTest {
    @Test
    fun everySpareAddressIsTriedOnceInOrder() {
        val state = DownloadExecutionAttemptState()
        state.activeSource = ResolvedDownloadSource("https://a", mimeType = "audio/flac", candidateUrls = listOf("https://b", "https://c"))
        val tried = buildList {
            while (state.moveToSpareSource()) {
                val next = checkNotNull(state.takeSpareSource())
                assertEquals("the format stays the same", "audio/flac", next.mimeType)
                assertNull("a spare source is used once", state.takeSpareSource())
                add(next.url)
                state.activeSource = next
            }
        }
        assertEquals(listOf("https://b", "https://c"), tried)
    }

    @Test
    fun withoutSpareAddressesTheUsualRetryDecides() {
        val state = DownloadExecutionAttemptState()
        assertFalse(state.moveToSpareSource())
        state.activeSource = ResolvedDownloadSource("https://a")
        assertFalse(state.moveToSpareSource())
        assertNull(state.takeSpareSource())
        assertTrue(state.activeSource?.candidateUrls.orEmpty().isEmpty())
    }
}
