package moe.ouom.neriplayer.core.player.download

import java.io.IOException
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.network.range.ChunkRequestIOException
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
    fun aModGetsItsLastAddressBackOnce() {
        val state = DownloadExecutionAttemptState()
        state.activeSource = ResolvedDownloadSource("https://a", candidateUrls = listOf("https://b"))
        val gone = ChunkRequestIOException(403, "HTTP 403")
        assertTrue(state.moveOn(gone, fromMod = true))
        assertNull("the spare address comes first", state.rejectedUrl)
        state.activeSource = state.takeSpareSource()
        assertTrue(state.moveOn(gone, fromMod = true))
        assertEquals(ModRejectedUrl("https://b", 403), state.rejectedUrl)
        assertNull("the next round asks the mod again", state.takeSpareSource())
        state.activeSource = ResolvedDownloadSource("https://c")
        assertFalse("only once in a download", state.moveOn(gone, fromMod = true))
    }

    @Test
    fun platformsAndOtherErrorsAreLeftToTheUsualRetry() {
        val state = DownloadExecutionAttemptState()
        assertFalse("nothing was tried yet", state.moveOn(ChunkRequestIOException(403, "HTTP 403"), fromMod = true))
        state.activeSource = ResolvedDownloadSource("https://a")
        assertFalse(state.moveOn(ChunkRequestIOException(403, "HTTP 403"), fromMod = false))
        assertFalse("the disk is full, a new address does not help", state.moveOn(IOException("no space"), fromMod = true))
        state.activeSource = ResolvedDownloadSource("https://a", candidateUrls = listOf("https://b"))
        assertFalse(state.moveOn(IllegalStateException("bug"), fromMod = true))
        assertTrue(state.moveOn(IOException("reset"), fromMod = false))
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
