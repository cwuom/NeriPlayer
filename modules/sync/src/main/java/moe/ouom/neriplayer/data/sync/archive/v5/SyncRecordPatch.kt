package moe.ouom.neriplayer.data.sync.archive.v5

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveCodec
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveLimits
import moe.ouom.neriplayer.data.sync.archive.compact.SyncCompactWire

/** 一条完整记录：类型、长度和 protobuf 内容。比较与补丁都以整条为单位 */
internal class SyncRecordFrame(val bytes: ByteArray) {
    private val hash = bytes.contentHashCode()
    override fun equals(other: Any?): Boolean = other is SyncRecordFrame && hash == other.hash && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = hash
}

internal class SyncRecordFrames(input: InputStream) {
    private val input = DataInputStream(input)

    fun next(): SyncRecordFrame? {
        val kind = input.read()
        if (kind < 0) return null
        val length = input.readInt()
        require(length in 0..SyncArchiveLimits.MAX_RECORD_BYTES) { "Invalid sync record size" }
        val bytes = ByteArray(length + HEADER_BYTES)
        bytes[0] = kind.toByte()
        for (index in 1 until HEADER_BYTES) bytes[index] = (length ushr (32 - index * 8)).toByte()
        input.readFully(bytes, HEADER_BYTES, length)
        return SyncRecordFrame(bytes)
    }

    private companion object { const val HEADER_BYTES = 5 }
}

/**
 * 相对远端基线的改动：照抄、跳过、插入三种操作按顺序排列。
 *
 * 听一首歌只改几条记录，补丁只有几 KB；基线不动，其他设备也不必重新下载和解包。
 */
internal object SyncRecordPatch {
    private const val COPY = 0
    private const val SKIP = 1
    private const val ADD = 2
    private const val WINDOW_RECORDS = 4096
    private const val WINDOW_BYTES = 4L * 1024 * 1024
    private val magic = "NPPTCH01".toByteArray(Charsets.US_ASCII)

    /** 写出补丁；超过 [maximumBytes] 说明改动太大，返回 false，由调用方重写基线 */
    fun write(base: InputStream, next: InputStream, output: OutputStream, maximumBytes: Long, checkActive: () -> Unit): Boolean {
        val source = Window(SyncRecordFrames(base))
        val target = Window(SyncRecordFrames(next))
        val writer = Writer(output, maximumBytes)
        while (writer.fits) {
            checkActive()
            val before = source.peek()
            val after = target.peek()
            if (before == null && after == null) return writer.finish()
            if (before != null && before == after) {
                source.drop()
                target.drop()
                writer.copy()
                continue
            }
            val (skipped, added) = nearestCommon(source, target)
            writer.skip(skipped)
            repeat(skipped) { source.drop() }
            writer.add(added) { target.drop() }
        }
        return false
    }

    /** 还原后的记录流；基线和补丁必须恰好用完，基线条数也要与清单一致。两个输入都归它关闭，打开失败时也一样 */
    fun apply(base: InputStream, baseRecords: Long, patch: InputStream, checkActive: () -> Unit): InputStream = try {
        PatchedRecords(base, baseRecords, patch, checkActive)
    } catch (failure: Throwable) {
        for (input in listOf(patch, base)) try { input.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
        throw failure
    }

    /** 在前方有限范围内找跳过与插入之和最小的公共记录；找不到就整段替换，由补丁大小决定是否重写基线 */
    private fun nearestCommon(source: Window, target: Window): Pair<Int, Int> {
        source.fill()
        target.fill()
        var best = source.size to target.size
        var distance = Int.MAX_VALUE
        for (added in 0 until target.size) {
            if (added >= distance) break
            val skipped = source.position(target[added]) ?: continue
            if (skipped + added < distance) {
                distance = skipped + added
                best = skipped to added
            }
        }
        return best
    }

    private class Window(private val frames: SyncRecordFrames) {
        private val buffer = ArrayDeque<SyncRecordFrame>()
        private val positions = HashMap<SyncRecordFrame, Long>()
        /** 内容相同的记录很少，只有它们才记下后面各次出现的位置 */
        private val repeats = HashMap<SyncRecordFrame, ArrayDeque<Long>>()
        private var first = 0L
        private var bytes = 0L
        val size: Int get() = buffer.size

        operator fun get(index: Int): SyncRecordFrame = buffer[index]

        fun position(frame: SyncRecordFrame): Int? = positions[frame]?.let { (it - first).toInt() }

        fun peek(): SyncRecordFrame? {
            if (buffer.isEmpty()) load()
            return buffer.firstOrNull()
        }

        fun fill() {
            while (buffer.size < WINDOW_RECORDS && bytes < WINDOW_BYTES) if (!load()) return
        }

        @IgnorableReturnValue
        fun drop(): SyncRecordFrame {
            val frame = buffer.removeFirst()
            bytes -= frame.bytes.size
            first++
            advancePosition(frame)
            return frame
        }

        /** 窗口里还有同样的记录时改指向下一条，后面才能继续照抄 */
        private fun advancePosition(frame: SyncRecordFrame) {
            val later = repeats[frame]
            if (later == null) {
                positions.remove(frame)
                return
            }
            positions[frame] = later.removeFirst()
            if (later.isEmpty()) repeats.remove(frame)
        }

        @IgnorableReturnValue
        private fun load(): Boolean {
            val frame = frames.next() ?: return false
            val position = first + buffer.size
            if (positions.putIfAbsent(frame, position) != null) repeats.getOrPut(frame) { ArrayDeque() }.addLast(position)
            buffer.addLast(frame)
            bytes += frame.bytes.size
            return true
        }
    }

    private class Writer(private val output: OutputStream, private val maximum: Long) {
        private var copied = 0L
        private var bytes = 0L
        /** 放不下时停在上限以内，之后不再写出任何内容 */
        var fits = true
            private set

        init { write(magic) }

        fun copy() { copied++ }

        fun skip(count: Int) {
            flushCopies()
            if (count > 0) operation(SKIP, count.toLong())
        }

        fun add(count: Int, next: () -> SyncRecordFrame) {
            flushCopies()
            if (count == 0) return
            operation(ADD, count.toLong())
            var left = count
            while (fits && left > 0) {
                write(next().bytes)
                left--
            }
        }

        fun finish(): Boolean {
            flushCopies()
            return fits
        }

        private fun flushCopies() {
            if (copied == 0L) return
            operation(COPY, copied)
            copied = 0L
        }

        private fun operation(kind: Int, count: Long) {
            write(SyncCompactWire.number((count shl 2) or kind.toLong()))
        }

        private fun write(content: ByteArray) {
            fits = fits && content.size <= maximum - bytes
            if (!fits) return
            output.write(content)
            bytes += content.size
        }
    }

    private class PatchedRecords(private val baseInput: InputStream, private var unread: Long, private val patch: InputStream,
        private val checkActive: () -> Unit) : InputStream() {
        private val base = SyncRecordFrames(baseInput)
        private val added = SyncRecordFrames(patch)
        private var current = ByteArray(0)
        private var position = 0
        private var operation = COPY
        private var remaining = 0L

        init { require(SyncCompactWire.bytes(patch, magic.size).contentEquals(magic)) { "Unknown sync patch version" } }

        override fun read(): Int = if (advance()) current[position++].toInt() and 255 else -1

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (!advance()) return -1
            val count = minOf(length, current.size - position)
            current.copyInto(bytes, offset, position, position + count)
            position += count
            return count
        }

        private fun advance(): Boolean {
            while (position == current.size) {
                if (remaining == 0L && !nextOperation()) return false
                remaining--
                val frame = (if (operation == ADD) added else base).next()
                requireNotNull(frame) { "Sync patch refers to missing records" }
                if (operation != ADD) unread--
                if (operation == SKIP) {
                    // 大批删除会在一次读取里连续跳过很多记录，外层来不及检查取消
                    checkActive()
                    continue
                }
                current = frame.bytes
                position = 0
            }
            return true
        }

        private fun nextOperation(): Boolean {
            val first = patch.read()
            if (first < 0) {
                require(base.next() == null && unread == 0L) { "Sync patch does not match its base" }
                return false
            }
            val wire = SyncCompactWire.readNumber(Prefixed(first, patch))
            operation = (wire and 3).toInt()
            remaining = wire ushr 2
            require(operation <= ADD && remaining > 0L) { "Invalid sync patch operation" }
            return true
        }

        override fun close() = try { patch.close() } finally { baseInput.close() }
    }

    private class Prefixed(private var first: Int, private val rest: InputStream) : InputStream() {
        override fun read(): Int = if (first >= 0) first.also { first = -1 } else rest.read()
    }
}

/** 读到末尾时核对总长度和哈希；读取方总会读完整条流才交出结果，不匹配的内容不会被采用 */
internal class SyncVerifiedRecords(source: InputStream, private val expectedBytes: Long, private val expectedHash: String) : InputStream() {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val input = DigestInputStream(source, digest)
    private var bytes = 0L
    private var verified = false

    override fun read(): Int = input.read().also { if (it < 0) verify() else count(1) }

    override fun read(target: ByteArray, offset: Int, length: Int): Int =
        input.read(target, offset, length).also { if (it < 0) verify() else count(it) }

    private fun count(read: Int) {
        bytes += read
        require(bytes <= expectedBytes) { "Sync records exceed declared bytes" }
    }

    private fun verify() {
        if (verified) return
        verified = true
        require(bytes == expectedBytes && SyncArchiveCodec.hex(digest.digest()) == expectedHash) { "Sync unpacked stream checksum mismatch" }
    }

    override fun close() = input.close()
}
