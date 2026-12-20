package moe.ouom.neriplayer.data.sync.archive.v5

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveCodec
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveLimits
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncRecordPatchTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `a small edit in a large library costs a few bytes plus the changed records`() {
        val base = (0 until 20_000).map { "song-$it" }
        val next = listOf("new") + base.take(9_000) + base.drop(9_001).map { if (it == "song-15000") "edited" else it }
        val patch = checkNotNull(patch(base, next))
        assertTrue("patch is ${patch.size} bytes", patch.size < 64)
        assertArrayEquals(stream(next), apply(base, patch))
    }

    @Test fun `any sequence of edits restores exactly`() {
        val random = Random(7)
        repeat(200) {
            val base = List(random.nextInt(0, 60)) { random.nextInt(0, 25).toString() }
            val next = base.toMutableList()
            repeat(random.nextInt(0, 12)) {
                when (random.nextInt(3)) {
                    0 -> next.add(random.nextInt(0, next.size + 1), random.nextInt(0, 40).toString())
                    1 -> if (next.isNotEmpty()) next.removeAt(random.nextInt(next.size))
                    else -> if (next.isNotEmpty()) next.add(random.nextInt(0, next.size), next.removeAt(random.nextInt(next.size)))
                }
            }
            assertArrayEquals("$base -> $next", stream(next), apply(base, checkNotNull(patch(base, next))))
        }
    }

    @Test fun `a record repeated further ahead is still copied after its first copy is used`() {
        val base = listOf("A", "B", "A", "T")
        val next = listOf("X", "A", "A", "T")
        val patch = checkNotNull(patch(base, next, maximum = 20))
        assertEquals(18, patch.size)
        assertArrayEquals(stream(next), apply(base, patch))
    }

    @Test fun `unrelated content is refused instead of growing past the limit`() {
        val base = (0 until 6_000).map { "old-$it" }
        val next = (0 until 6_000).map { "new-$it" }
        assertNull(patch(base, next, maximum = 4_096))
        assertArrayEquals(stream(next), apply(base, checkNotNull(patch(base, next))))
    }

    @Test fun `a patch that does not fit its base is rejected`() {
        val base = listOf("a", "b", "c")
        val patch = checkNotNull(patch(base, listOf("a", "x", "c")))
        for (broken in listOf(base.dropLast(1), base + "d")) assertThrows(IllegalArgumentException::class.java) { apply(broken, patch) }
        for (count in listOf(2L, 4L)) assertThrows(IllegalArgumentException::class.java) { apply(base, patch, count) }
        assertThrows(IllegalArgumentException::class.java) { apply(base, "NPPTCH02".toByteArray()) }
        val magic = "NPPTCH01".toByteArray()
        // 第一项是未知操作，第二项是零次照抄
        for (operation in listOf(7, 0)) assertThrows(IllegalArgumentException::class.java) { apply(base, magic + operation.toByte()) }
    }

    @Test fun `opening a broken patch closes both inputs and keeps the original failure`() {
        val closed = ArrayList<String>()
        fun tracked(name: String, content: ByteArray, failure: IOException? = null) = object : FilterInputStream(content.inputStream()) {
            override fun close() { closed += name; failure?.let { throw it } }
        }
        val cleanup = IOException("close failed")
        val failure = assertThrows(IllegalArgumentException::class.java) {
            SyncRecordPatch.apply(tracked("base", stream(listOf("a")), cleanup), 1, tracked("patch", "NPPTCH02".toByteArray())) {}
        }
        assertEquals(listOf("patch", "base"), closed)
        assertSame(cleanup, failure.suppressed.single())
    }

    @Test fun `a long run of skipped records can be cancelled inside one read`() {
        val base = (0 until 3_000).map { "old-$it" }
        val patch = checkNotNull(patch(base, base.takeLast(1)))
        var checks = 0
        val cancelled = CancellationException("stop")
        val input = SyncRecordPatch.apply(stream(base).inputStream(), base.size.toLong(), patch.inputStream()) { if (++checks == 10) throw cancelled }
        assertSame(cancelled, assertThrows(CancellationException::class.java) { input.read(ByteArray(64), 0, 64) })
        assertEquals(10, checks)
    }

    @Test fun `records with an impossible length are rejected before allocation`() {
        for (length in listOf(-1, SyncArchiveLimits.MAX_RECORD_BYTES + 1)) {
            val bytes = ByteArrayOutputStream().also { DataOutputStream(it).run { writeByte(1); writeInt(length) } }.toByteArray()
            assertThrows(IllegalArgumentException::class.java) { SyncRecordFrames(bytes.inputStream()).next() }
        }
    }

    @Test fun `verified records reject a different length or hash at the end`() {
        val content = stream(listOf("a", "b"))
        val hash = SyncArchiveCodec.digest(content)
        fun read(bytes: Long, expected: String) = SyncVerifiedRecords(content.inputStream(), bytes, expected).use { it.readBytes() }
        assertArrayEquals(content, read(content.size.toLong(), hash))
        assertThrows(IllegalArgumentException::class.java) { read(content.size - 1L, hash) }
        assertThrows(IllegalArgumentException::class.java) { read(content.size + 1L, hash) }
        assertThrows(IllegalArgumentException::class.java) { read(content.size.toLong(), SyncArchiveCodec.digest(byteArrayOf(1))) }
        SyncVerifiedRecords(content.inputStream(), content.size.toLong(), hash).use { input ->
            repeat(content.size) { assertEquals(content[it], input.read().toByte()) }
            assertEquals(-1, input.read())
            assertEquals(-1, input.read())
        }
    }

    @Test fun `the retained base is used only while it is intact`() {
        val content = stream(listOf("a", "b"))
        val records = SyncArchiveV5Records(SyncArchiveV5Format.EMPTY_STREAM, 2, content.size.toLong(), SyncArchiveCodec.digest(content))
        val file = File(temporary.root, "base.records")
        val retained = SyncRetainedRecords(file)
        assertNull(retained.find(records) {})
        assertNull(retained.find(SyncArchiveV5Format.EMPTY_RECORDS) {})
        retained.adopt(temporary.newFile().apply { writeBytes(content) })
        assertSame(file, retained.find(records) {})
        val cancelled = CancellationException("stop")
        assertSame(cancelled, assertThrows(CancellationException::class.java) { retained.find(records) { throw cancelled } })
        retained.adopt(file)
        assertArrayEquals(content, file.readBytes())
        file.writeBytes(content.copyOf().also { it[6] = 9 })
        assertNull(retained.find(records) {})
        retained.clear()
        assertFalse(file.exists())
    }

    private fun stream(records: List<String>): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { output ->
            for (record in records) {
                val payload = record.toByteArray()
                output.writeByte(1)
                output.writeInt(payload.size)
                output.write(payload)
            }
        }
    }.toByteArray()

    private fun patch(base: List<String>, next: List<String>, maximum: Long = Long.MAX_VALUE): ByteArray? {
        val output = ByteArrayOutputStream()
        val fits = SyncRecordPatch.write(stream(base).inputStream(), stream(next).inputStream(), output, maximum) {}
        assertTrue("wrote ${output.size()} bytes", output.size() <= maximum)
        return output.toByteArray().takeIf { fits }
    }

    private fun apply(base: List<String>, patch: ByteArray, count: Long = base.size.toLong()): ByteArray =
        SyncRecordPatch.apply(stream(base).inputStream(), count, patch.inputStream()) {}.use { it.readBytes() }
}
