package moe.ouom.neriplayer.data.sync.archive.compact

import moe.ouom.neriplayer.data.sync.archive.SyncArchiveStaging
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

internal object SyncArchiveCompactRecords {
    private val MAIN_MAGIC = "NPCOMP01".toByteArray(Charsets.US_ASCII)
    private val LEGACY_MAGIC = "NPORDR01".toByteArray(Charsets.US_ASCII)
    /** V5 的基线很少重写，块大一些压得更小；V4 每次改动都要重传所在的块，块必须小 */
    private val BASELINE_BLOCKS = StableBlocks(1024 * 1024, 1023L)
    private val EDITABLE_BLOCKS = StableBlocks(64 * 1024, 255L)

    /** 边界由记录内容决定，前面增减记录时后面的块保持原样 */
    private class StableBlocks(private val minimumBytes: Int, private val mask: Long) {
        fun endsAt(raw: ByteArray, blockBytes: Int): Boolean =
            blockBytes >= minimumBytes && CRC32().apply { update(raw) }.value and mask == 0L
    }

    class Packed internal constructor(
        val mainParts: List<File>,
        val legacyParts: List<File>,
        val poolParts: List<File>,
        private val directory: File
    ) : Closeable {
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            check(directory.deleteRecursively()) { "Unable to release compact archive staging" }
        }
    }

    /** 单独成流的记录，不依赖其他流的字典；正文已是引用，不再抽取歌词 */
    fun packAlone(records: InputStream, workspace: File, checkActive: () -> Unit): Packed =
        pack(records, ByteArray(0).inputStream(), workspace, poolLyrics = false, BASELINE_BLOCKS, checkActive)

    fun pack(main: InputStream, legacy: InputStream, workspace: File, checkActive: () -> Unit): Packed =
        pack(main, legacy, workspace, poolLyrics = true, EDITABLE_BLOCKS, checkActive)

    private fun pack(
        main: InputStream,
        legacy: InputStream,
        workspace: File,
        poolLyrics: Boolean,
        blocks: StableBlocks,
        checkActive: () -> Unit
    ): Packed {
        checkActive()
        val directory = SyncArchiveStaging.createDirectory(workspace, "compact-")
        try {
            SyncLyricPoolFiles(directory, checkActive = checkActive).use { pool ->
                val mainParts = ArrayList<File>()
                val legacyParts = ArrayList<File>()
                var block = SyncCompactBlock(pool, checkActive, poolLyrics)
                fun flush() {
                    if (block.count == 0) return
                    val encoded = block.encode()
                    val mainPart = File(directory, "main-${mainParts.size}")
                    mainPart.outputStream().buffered().use { output ->
                        if (mainParts.isEmpty()) output.write(MAIN_MAGIC)
                        output.write(0)
                        SyncCompactWire.writePart(output, encoded.main)
                    }
                    val legacyPart = File(directory, "legacy-${legacyParts.size}")
                    legacyPart.outputStream().buffered().use { output ->
                        if (legacyParts.isEmpty()) output.write(LEGACY_MAGIC)
                        SyncCompactWire.writePart(output, encoded.legacy)
                    }
                    mainParts += mainPart
                    legacyParts += legacyPart
                    block = SyncCompactBlock(pool, checkActive, poolLyrics)
                }
                fun literal(input: InputStream, kind: Int, length: Int, legacyRecord: Boolean) {
                    flush()
                    val part = File(directory, "main-${mainParts.size}")
                    part.outputStream().buffered().use { output ->
                        if (mainParts.isEmpty()) output.write(MAIN_MAGIC)
                        output.write(if (legacyRecord) 2 else 1)
                        output.write(kind)
                        SyncCompactWire.writeNumber(output, length.toLong())
                        copy(input, output, length.toLong(), checkActive)
                    }
                    mainParts += part
                }
                fun encode(raw: ByteArray, kind: Int, legacyRecord: Boolean) {
                    val parsed = try { block.parse(kind, raw) } catch (_: CompactLiteralRequired) {
                        return literal(raw.inputStream(), kind, raw.size, legacyRecord)
                    }
                    if (!block.accepts(parsed)) flush()
                    if (!block.accepts(parsed)) literal(raw.inputStream(), kind, raw.size, legacyRecord)
                    else block.add(parsed, legacyRecord)
                    if (blocks.endsAt(raw, block.metadataBytes)) flush()
                }
                fun consume(input: InputStream, legacyRecord: Boolean) {
                    val frames = DataInputStream(input)
                    while (true) {
                        checkActive()
                        val kind = frames.read()
                        if (kind < 0) break
                        val length = frames.readInt()
                        require(length in 0..SyncCompactWire.MAX_RECORD_BYTES) { "Original record exceeds safe budget" }
                        if (length > SyncCompactWire.BLOCK_BYTES) literal(frames, kind, length, legacyRecord)
                        else encode(SyncCompactWire.bytes(frames, length), kind, legacyRecord)
                    }
                }
                consume(main, false)
                // 旧来源从不改变，单独成块后不会随曲库的改动重传
                flush()
                consume(legacy, true)
                flush()
                if (mainParts.isEmpty()) mainParts += File(directory, "main-empty").apply { writeBytes(MAIN_MAGIC) }
                if (legacyParts.isEmpty()) legacyParts += File(directory, "legacy-empty").apply { writeBytes(LEGACY_MAGIC) }
                return Packed(mainParts, legacyParts, pool.encode(), directory)
            }
        } catch (failure: Throwable) {
            directory.deleteRecursively()
            throw failure
        }
    }

    fun unpackAlone(records: InputStream, output: OutputStream, expectedBytes: Long, workspace: File, checkActive: () -> Unit) {
        SyncArchiveStaging.createDirectory(workspace, "compact-read-").let { directory ->
            SyncLyricPoolFiles.decode(SyncLyricPoolFiles.emptyStream(), directory, 0L, checkActive).use { index ->
                require(SyncCompactWire.bytes(records, MAIN_MAGIC.size).contentEquals(MAIN_MAGIC)) { "Unknown compact record version" }
                RecordReader(records, null, index, output, NoOutput, expectedBytes, 0L, checkActive).restore()
            }
        }
    }

    fun unpack(
        main: InputStream,
        legacy: InputStream,
        pool: InputStream,
        mainOutput: OutputStream,
        legacyOutput: OutputStream,
        expectedMainBytes: Long,
        expectedLegacyBytes: Long,
        workspace: File? = null,
        checkActive: () -> Unit
    ) {
        checkActive()
        val maximumPoolBytes = streamBudget(expectedMainBytes, expectedLegacyBytes)
        val directory = SyncArchiveStaging.createDirectory(workspace, "compact-read-")
        try {
            SyncLyricPoolFiles.decode(pool, directory, maximumPoolBytes, checkActive).use { index ->
                require(SyncCompactWire.bytes(main, MAIN_MAGIC.size).contentEquals(MAIN_MAGIC)) { "Unknown compact record version" }
                require(SyncCompactWire.bytes(legacy, LEGACY_MAGIC.size).contentEquals(LEGACY_MAGIC)) { "Unknown compact order version" }
                RecordReader(main, legacy, index, mainOutput, legacyOutput, expectedMainBytes, expectedLegacyBytes, checkActive).restore()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun streamBudget(main: Long, legacy: Long): Long {
        require(main >= 0) { "Invalid main stream budget" }
        require(legacy >= 0) { "Invalid legacy stream budget" }
        require(main <= Long.MAX_VALUE - legacy) { "Original stream budget overflow" }
        return main + legacy
    }

    /** [legacy] 为空表示记录单独成流，块内不再有第二种顺序 */
    private class RecordReader(private val main: InputStream, private val legacy: InputStream?,
                               private val pool: SyncLyricPoolFiles.Index, mainOutput: OutputStream,
                               legacyOutput: OutputStream, mainBytes: Long, legacyBytes: Long,
                               private val checkActive: () -> Unit) {
        private val mainOutput = CountedOutput(mainOutput, mainBytes)
        private val legacyOutput = CountedOutput(legacyOutput, legacyBytes)

        fun restore() {
            while (true) {
                checkActive()
                val mode = main.read()
                if (mode < 0) break
                when (mode) {
                    0 -> SyncCompactBlock.decode(SyncCompactWire.part(main), legacy?.let { SyncCompactWire.part(it) } ?: SyncCompactBlock.EMPTY_ORDER,
                        pool, mainOutput, legacyOutput, checkActive)
                    1, 2 -> literal(mode)
                    else -> error("Unknown compact block mode")
                }
            }
            legacy?.let(SyncCompactWire::exhausted)
            mainOutput.finish()
            legacyOutput.finish()
        }

        private fun literal(mode: Int) {
            require(mode == 1 || legacy != null) { "Unexpected legacy record" }
            val kind = main.read()
            require(kind >= 0) { "Truncated compact literal kind" }
            val length = SyncCompactWire.count(main, SyncCompactWire.MAX_RECORD_BYTES)
            val output = if (mode == 1) mainOutput else legacyOutput
            val frame = DataOutputStream(output)
            frame.writeByte(kind)
            frame.writeInt(length)
            copy(main, output, length.toLong(), checkActive)
        }
    }

    private fun copy(input: InputStream, output: OutputStream, length: Long, checkActive: () -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            require(count >= 0) { "Truncated original record payload" }
            if (count == 0) continue
            output.write(buffer, 0, count)
            remaining -= count
        }
    }

    private object NoOutput : OutputStream() {
        override fun write(value: Int) = error("Unexpected legacy record")
    }

    private class CountedOutput(private val output: OutputStream, private val maximum: Long) : OutputStream() {
        var count = 0L
            private set

        fun finish() = require(count == maximum) { "Restored compact stream length mismatch" }

        override fun write(value: Int) {
            require(count < maximum) { "Restored stream exceeds original budget" }
            output.write(value)
            count++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            require(length.toLong() <= maximum - count) { "Restored stream exceeds original budget" }
            output.write(bytes, offset, length)
            count += length
        }
    }
}
