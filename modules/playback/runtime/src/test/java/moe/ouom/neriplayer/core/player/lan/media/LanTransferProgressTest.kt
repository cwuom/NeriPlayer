package moe.ouom.neriplayer.core.player.lan.media

import org.junit.Assert.assertEquals
import org.junit.Test

class LanTransferProgressTest {
    @Test fun fastReadsDoNotFloodTheMainThreadButCompletionAndTheNextDownloadRemainVisible() {
        var now = 0L
        val changes = mutableListOf<Pair<Long, Long>>()
        val progress = LanTransferProgress({ now }) { received, total, _ -> changes += received to total }
        progress.report(0, 1000)
        repeat(99) { now++; progress.report(now, 1000) }
        assertEquals(listOf(0L to 1000L), changes)
        now = 100; progress.report(500, 1000)
        now = 101; progress.report(1000, 1000)
        progress.report(1000, 1000)
        progress.report(0, 2000)
        assertEquals(listOf(0L to 1000L, 500L to 1000L, 1000L to 1000L, 0L to 2000L), changes)
    }

    @Test fun aDownloadOfUnknownLengthIsShownToo() {
        val changes = mutableListOf<Pair<Long, Long>>()
        val progress = LanTransferProgress({ 0L }) { received, total, _ -> changes += received to total }
        progress.report(-1, 100)
        progress.report(1, -1)
        progress.report(100, 0)
        assertEquals(listOf(100L to 0L), changes)
    }
}
