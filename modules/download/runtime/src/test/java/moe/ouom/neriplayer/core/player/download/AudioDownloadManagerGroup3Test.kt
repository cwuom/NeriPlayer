package moe.ouom.neriplayer.core.player.download

import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.core.player.download.transfer.copyHlsSegmentImpl
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsSegmentSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import okio.Buffer
import moe.ouom.neriplayer.data.traffic.TrafficByteAccumulator


class AudioDownloadManagerGroup3Test : AudioDownloadManagerTestSupport() {

    @Test
    fun `hls checkpoint requires a durable prefix digest`() {
        val digest = "a".repeat(64)
        val state = HlsResumeState(
            playlistFingerprint = digest,
            nextSegmentIndex = 1,
            downloadedBytes = 3L
        )

        assertTrue(
            "checkpoint must bind the durable output prefix",
            AudioDownloadManager.hlsResumeStore.serialize(state)
                .contains("durablePrefixSha256")
        )
        assertEquals(
            null,
            AudioDownloadManager.hlsResumeStore.deserialize(
                """{"format":"hls-resume-v2","playlistDigestSha256":"$digest","nextSegmentIndex":1,"downloadedBytes":3}"""
            )
        )
    }

    @Test
    fun `hls resume rejects a same length file with a different durable prefix`() {
        val state = HlsResumeState(
            playlistFingerprint = "a".repeat(64),
            nextSegmentIndex = 2,
            downloadedBytes = 8L,
            durablePrefixSha256 = "b".repeat(64)
        )

        assertFalse(
            AudioDownloadManager.hlsResumeStore.isCompatible(
                state = state,
                actualFileLength = 8L,
                actualPrefixSha256 = "c".repeat(64),
                segmentCount = 3
            )
        )
        assertTrue(
            AudioDownloadManager.hlsResumeStore.isCompatible(
                state = state,
                actualFileLength = 8L,
                actualPrefixSha256 = "b".repeat(64),
                segmentCount = 3
            )
        )
        assertFalse(
            AudioDownloadManager.hlsResumeStore.isCompatible(
                state = state,
                actualFileLength = 7L,
                actualPrefixSha256 = "b".repeat(64),
                segmentCount = 3
            )
        )
        assertFalse(
            AudioDownloadManager.hlsResumeStore.isCompatible(
                state = state.copy(playlistFingerprint = "legacy-int"),
                actualFileLength = 8L,
                actualPrefixSha256 = "b".repeat(64),
                segmentCount = 3
            )
        )
    }

    @Test
    fun `hls playlist fingerprint is stable sha256 structured summary`() {
        val urls = listOf(
            "https://example.com/seg-1.ts",
            "https://example.com/seg-2.ts"
        )
        val fingerprint = AudioDownloadManager.hlsResumeStore.buildPlaylistFingerprint(urls)
        assertEquals(64, fingerprint.length)
        assertEquals(fingerprint, AudioDownloadManager.hlsResumeStore.buildPlaylistFingerprint(urls))
        assertNotEquals(
            fingerprint,
            AudioDownloadManager.hlsResumeStore.buildPlaylistFingerprint(urls + "https://example.com/seg-3.ts")
        )
        assertEquals(
            fingerprint,
            AudioDownloadManager.hlsResumeStore.buildPlaylistFingerprint(
                listOf(
                    "https://example.com/seg-1.ts?sig=rotated&expire=2",
                    "https://example.com/seg-2.ts?token=new"
                )
            )
        )
    }

    @Test
    fun `hls playlist fingerprint keeps byte range identity`() {
        val first = AudioDownloadManager.hlsResumeStore.buildPlaylistFingerprint(
            listOf("https://example.com/seg.ts?range=0-99")
        )
        val second = AudioDownloadManager.hlsResumeStore.buildPlaylistFingerprint(
            listOf("https://example.com/seg.ts?range=100-199")
        )

        assertNotEquals(first, second)
    }

    @Test
    fun `hls resume accepts only durable prefix and can discard an extra tail`() {
        val state = HlsResumeState(
            playlistFingerprint = "a".repeat(64),
            nextSegmentIndex = 2,
            downloadedBytes = 8L,
            durablePrefixSha256 = "b".repeat(64)
        )

        assertTrue(
            AudioDownloadManager.hlsResumeStore.isCompatible(
                state = state,
                actualFileLength = 12L,
                actualPrefixSha256 = "b".repeat(64),
                segmentCount = 3
            )
        )
        assertFalse(
            AudioDownloadManager.hlsResumeStore.isCompatible(
                state = state.copy(nextSegmentIndex = 0),
                actualFileLength = 12L,
                actualPrefixSha256 = "b".repeat(64),
                segmentCount = 3
            )
        )
    }

    @Test
    fun `hls checkpoint cannot be reused by a different operation`() {
        val state = HlsResumeState(
            playlistFingerprint = "a".repeat(64),
            nextSegmentIndex = 1,
            downloadedBytes = 8L,
            durablePrefixSha256 = "b".repeat(64),
            operationId = "operation-a"
        )

        assertTrue(
            AudioDownloadManager.hlsResumeStore.isOwnedByOperation(
                state = state,
                operationId = "operation-a"
            )
        )
        assertFalse(
            AudioDownloadManager.hlsResumeStore.isOwnedByOperation(
                state = state,
                operationId = "operation-b"
            )
        )
        assertFalse(
            AudioDownloadManager.hlsResumeStore.isOwnedByOperation(
                state = state.copy(operationId = ""),
                operationId = "operation-a"
            )
        )
        assertFalse(
            AudioDownloadManager.hlsResumeStore.isOwnedByOperation(
                state = state,
                operationId = ""
            )
        )
    }

    @Test
    fun `hls segment copy streams and strips only leading id3`() {
        val id3TagPayload = byteArrayOf(1, 2, 3, 4)
        val id3Header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            4, 0, 0, 0, 0, 0, id3TagPayload.size.toByte()
        )
        val payload = ByteArray(128 * 1024) { index -> (index and 0x7f).toByte() }
        val source = Buffer()
            .write(id3Header)
            .write(id3TagPayload)
            .write(payload)
        val sink = Buffer()
        val traffic = TrafficByteAccumulator(Long.MAX_VALUE) {}

        val copied = copyHlsSegmentImpl(source, sink, traffic)

        assertEquals(payload.size.toLong(), copied)
        assertTrue(sink.readByteArray().contentEquals(payload))
    }

    @Test
    fun `hls segment copy skips an id3v24 footer`() {
        val id3Header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            4, 0, 0x10, 0, 0, 0, 0
        )
        val footer = ByteArray(10) { 0x7f }
        val payload = byteArrayOf(1, 2, 3, 4)
        val source = Buffer().write(id3Header).write(footer).write(payload)
        val sink = Buffer()

        val copied = copyHlsSegmentImpl(
            source = source,
            sink = sink,
            trafficAccumulator = TrafficByteAccumulator(Long.MAX_VALUE) {}
        )

        assertEquals(payload.size.toLong(), copied)
        assertTrue(sink.readByteArray().contentEquals(payload))
    }

    @Test
    fun `hls parser accepts method none and requires a completed playlist`() {
        val completed = """
            #EXTM3U
            #EXT-X-KEY:METHOD=NONE
            segment.aac
            #EXT-X-ENDLIST
        """.trimIndent()

        assertEquals(
            listOf("https://cdn.example/music/segment.aac"),
            AudioHlsSegmentSupport.parseSegmentUrls(
                playlistUrl = "https://cdn.example/music/final.m3u8",
                playlistText = completed
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            AudioHlsSegmentSupport.parseSegmentUrls(
                playlistUrl = "https://cdn.example/music/live.m3u8",
                playlistText = "#EXTM3U\nsegment.aac"
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioHlsSegmentSupport.parseSegmentUrls(
                playlistUrl = "https://cdn.example/music/encrypted.m3u8",
                playlistText = completed.replace("METHOD=NONE", "METHOD=AES-128")
            )
        }
    }

    @Test
    fun `hls segment copy rejects a truncated response when length is known`() {
        val source = Buffer().write(byteArrayOf(1, 2, 3))
        val sink = Buffer()
        val traffic = TrafficByteAccumulator(Long.MAX_VALUE) {}

        assertThrows(IllegalStateException::class.java) {
            copyHlsSegmentImpl(
                source = source,
                sink = sink,
                trafficAccumulator = traffic,
                expectedRawBytes = 4L
            )
        }
    }

    @Test
    fun `retry wake signal version advances and wraps safely`() {
        assertEquals(2L, AudioDownloadTransferPolicy.advanceRetryWakeSignalVersion(1L))
        assertEquals(0L, AudioDownloadTransferPolicy.advanceRetryWakeSignalVersion(Long.MAX_VALUE))
    }

    @Test
    fun `new transfer clears stale core marker before registering operation`() {
        val source = projectFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/" +
                "runtime/AudioDownloadSongExecution.kt"
        ).readText()
        val body = methodBody(source, "executeDownloadSong")
        val clearIndex = body.indexOf("operationRegistry.clearCoreCommitted(")
        val beginIndex = body.indexOf("beginSongDownloadOperation(")

        assertTrue(clearIndex >= 0)
        assertTrue(beginIndex > clearIndex)
    }
}
