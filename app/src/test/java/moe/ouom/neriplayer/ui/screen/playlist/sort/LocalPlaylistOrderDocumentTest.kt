package moe.ouom.neriplayer.ui.screen.playlist.sort

import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistOrderDocumentTest {
    @Test
    fun `utf8 text is kept even when it contains a replacement character`() {
        val text = "\uFFFDA\n晴天"

        assertEquals(text, loadedText(text.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `gbk text is decoded when it is not valid utf8`() {
        val text = "晴天 - 周杰伦"

        assertEquals(text, loadedText(text.toByteArray(Charset.forName("GBK"))))
    }

    @Test
    fun `utf16 with a byte order mark is decoded`() {
        val text = "晴天\n稻香"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)

        assertEquals(text, loadedText(bytes))
    }

    @Test
    fun `bytes that are neither utf8 nor gbk are unreadable`() {
        val result = decodePlaylistOrderDocument(byteArrayOf(0xFF.toByte(), 0x41))

        assertSame(PlaylistOrderDocumentResult.Unreadable, result)
    }

    @Test
    fun `empty and blank documents are empty`() {
        assertSame(PlaylistOrderDocumentResult.Empty, decodePlaylistOrderDocument(ByteArray(0)))
        assertSame(PlaylistOrderDocumentResult.Empty, decodePlaylistOrderDocument(" \n\t".toByteArray()))
    }

    @Test
    fun `bounded read accepts the limit and rejects one byte more`() {
        val limit = DEFAULT_BUFFER_SIZE * 2 + 7

        val atLimit = readBoundedBytes(ByteArrayInputStream(ByteArray(limit)), limit)
        val overLimit = readBoundedBytes(ByteArrayInputStream(ByteArray(limit + 1)), limit)

        assertEquals(limit, atLimit?.size)
        assertNull(overLimit)
    }

    @Test
    fun `unmatched preview bounds both entry count and entry length`() {
        val emoji = "\uD83C\uDFB5"
        val boundary = "a".repeat(UNMATCHED_PREVIEW_MAX_CHARS - 1) + emoji
        val entries = listOf("x".repeat(1_000_000), boundary, "short", "fourth")

        val preview = previewUnmatchedEntries(entries)

        assertEquals(3, preview.size)
        assertTrue(preview.all { it.length <= UNMATCHED_PREVIEW_MAX_CHARS + 1 })
        assertEquals("x".repeat(UNMATCHED_PREVIEW_MAX_CHARS) + "\u2026", preview[0])
        assertEquals("a".repeat(UNMATCHED_PREVIEW_MAX_CHARS - 1) + "\u2026", preview[1])
        assertEquals("short", preview[2])
    }

    private fun loadedText(bytes: ByteArray): String {
        val result = decodePlaylistOrderDocument(bytes)
        assertTrue("expected Loaded but was $result", result is PlaylistOrderDocumentResult.Loaded)
        return (result as PlaylistOrderDocumentResult.Loaded).text
    }
}
