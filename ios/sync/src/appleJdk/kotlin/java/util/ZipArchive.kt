@file:Suppress("PackageDirectoryMismatch")

package java.util.zip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.io.checkRange
import java.time.LocalDate

private const val LOCAL = 0x04034b50
private const val CENTRAL = 0x02014b50
private const val END = 0x06054b50
private const val DESCRIPTOR = 0x08074b50
private const val LOCAL_BYTES = 30
private const val CENTRAL_BYTES = 46
private const val END_BYTES = 22

private const val STORED = 0
private const val DEFLATED = 8
private const val VERSION = 20
private const val ENCRYPTED = 1
private const val SIZES_AFTERWARDS = 1 shl 3
private const val UTF8_NAMES = 1 shl 11
private const val UNKNOWN = 0xffffffffL

private const val DAY_SECONDS = 86_400L
private const val DOS_YEAR = 1980

class ZipEntry(val name: String) {
    /** 毫秒。写进文件时只精确到两秒，1980 年以前的写不进去 */
    var time: Long = -1L
    var size: Long = -1L
        internal set
    internal var compressedSize: Long = -1L
    internal var crc: Long = 0L
    internal var method: Int = DEFLATED
    internal var offset: Long = 0L

    val isDirectory: Boolean get() = name.endsWith("/")
    override fun toString(): String = name
}

private class Fields(private val bytes: ByteArray) {
    fun short(at: Int): Int = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)
    fun int(at: Int): Int = short(at) or (short(at + 2) shl 16)
    fun size(at: Int): Long = int(at).toLong() and UNKNOWN
}

private fun OutputStream.short(value: Int) {
    write(value and 0xff)
    write((value ushr 8) and 0xff)
}

private fun OutputStream.int(value: Long) {
    short((value and 0xffff).toInt())
    short(((value ushr 16) and 0xffff).toInt())
}

/** 名字不是 UTF-8 时，JDK 抛出的也是这一种 */
private fun nameOf(bytes: ByteArray): String = try {
    bytes.decodeToString(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    throw IllegalArgumentException("malformed name in a ZIP file")
}

class ZipOutputStream(private val target: OutputStream) : OutputStream() {
    private val entries = LinkedHashMap<String, ZipEntry>()
    private var current: ZipEntry? = null
    private var content = ByteArrayOutputStream()
    private val crc = CRC32()
    private var written = 0L
    private var closed = false

    fun putNextEntry(entry: ZipEntry) {
        closeEntry()
        if (entries.put(entry.name, entry) != null) throw ZipException("duplicate entry: ${entry.name}")
        current = entry
        crc.reset()
        content = ByteArrayOutputStream()
    }

    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (current == null) throw ZipException("no current ZIP entry")
        crc.update(bytes, offset, length)
        content.write(bytes, offset, length)
    }

    fun closeEntry() {
        val entry = current ?: return
        current = null
        val packed = ByteArrayOutputStream()
        RawDeflaterStream(packed).use { content.writeTo(it) }
        entry.size = content.size().toLong()
        entry.compressedSize = packed.size().toLong()
        entry.crc = crc.value
        entry.offset = written
        val name = entry.name.encodeToByteArray()
        emit { out ->
            out.int(LOCAL.toLong())
            out.describe(entry, name)
            out.short(0)
            out.write(name)
            packed.writeTo(out)
        }
    }

    /** 两处目录里都有的那几项 */
    private fun OutputStream.describe(entry: ZipEntry, name: ByteArray) {
        val seconds = entry.time.floorDiv(1000L)
        val date = LocalDate.ofEpochDay(seconds.floorDiv(DAY_SECONDS))
        val time = seconds.mod(DAY_SECONDS).toInt()
        val fits = date.year >= DOS_YEAR
        short(VERSION)
        short(UTF8_NAMES)
        short(DEFLATED)
        short(if (fits) ((time / 3600) shl 11) or ((time / 60 % 60) shl 5) or (time % 60 / 2) else 0)
        short(if (fits) ((date.year - DOS_YEAR) shl 9) or (date.monthValue shl 5) or date.dayOfMonth else (1 shl 5) or 1)
        int(entry.crc)
        int(entry.compressedSize)
        int(entry.size)
        short(name.size)
    }

    private fun emit(block: (OutputStream) -> Unit) {
        val part = ByteArrayOutputStream()
        block(part)
        part.writeTo(target)
        written += part.size()
    }

    override fun flush() = target.flush()

    override fun close() {
        if (closed) return
        closed = true
        try {
            closeEntry()
            val start = written
            for (entry in entries.values) emit { out ->
                val name = entry.name.encodeToByteArray()
                out.int(CENTRAL.toLong())
                out.short(VERSION)
                out.describe(entry, name)
                // 附加内容、注释、分卷和属性都没有
                repeat(4) { out.short(0) }
                out.int(0L)
                out.int(entry.offset)
                out.write(name)
            }
            val length = written - start
            emit { out ->
                out.int(END.toLong())
                out.int(0L)
                repeat(2) { out.short(entries.size) }
                out.int(length)
                out.int(start)
                out.short(0)
            }
        } finally {
            target.close()
        }
    }
}

/** 从头往后一项一项读，不看末尾的目录，和 JDK 一样 */
class ZipInputStream(source: InputStream) : InputStream() {
    /** 解压时多读进来的字节放回这里，下一项从它们开始 */
    private class Rewinding(private val source: InputStream) : InputStream() {
        private var kept = ByteArrayInputStream(ByteArray(0))

        fun giveBack(bytes: ByteArray) { kept = ByteArrayInputStream(bytes + kept.readBytes()) }
        override fun read(): Int = kept.read().let { if (it < 0) source.read() else it }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = kept.read(bytes, offset, length).let { if (it < 0) source.read(bytes, offset, length) else it }
        override fun close() = source.close()

        /** 一个字节都没有时返回空，读到一半没了就是文件不完整 */
        fun take(count: Int): ByteArray? {
            val bytes = ByteArray(count)
            var done = 0
            while (done < count) {
                val read = read(bytes, done, count - done)
                if (read < 0) return if (done == 0) null else throw EOFException("the ZIP file ends too early")
                done += read
            }
            return bytes
        }

        fun need(count: Int): ByteArray = if (count == 0) ByteArray(0) else take(count) ?: throw EOFException("the ZIP file ends too early")
    }

    private val source = Rewinding(source)
    private val crc = CRC32()
    private var entry: ZipEntry? = null
    private var inflater: RawInflaterStream? = null
    private var hasDescriptor = false
    private var left = 0L
    private var total = 0L
    private var isDone = true

    val nextEntry: ZipEntry?
        get() {
            closeEntry()
            val header = source.take(LOCAL_BYTES)?.let(::Fields) ?: return null
            if (header.int(0) != LOCAL) return null
            val flags = header.short(6)
            val next = ZipEntry(nameOf(source.need(header.short(26))))
            source.need(header.short(28))
            if (flags and ENCRYPTED != 0) throw ZipException("encrypted ZIP entry not supported")
            next.method = header.short(8)
            hasDescriptor = flags and SIZES_AFTERWARDS != 0
            if (!hasDescriptor) {
                next.crc = header.size(14)
                next.compressedSize = header.size(18)
                next.size = header.size(22)
            }
            when {
                next.method == DEFLATED -> inflater = RawInflaterStream(source)
                next.method != STORED -> throw ZipException("unsupported compression method")
                hasDescriptor -> throw ZipException("only DEFLATED entries can have EXT descriptor")
                next.compressedSize == UNKNOWN -> throw ZipException("the entry is too large")
            }
            left = next.compressedSize
            total = 0L
            crc.reset()
            isDone = false
            entry = next
            return next
        }

    override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        checkRange(bytes, offset, length)
        if (isDone) return -1
        if (length == 0) return 0
        val packed = inflater
        val count = when {
            packed != null -> packed.read(bytes, offset, length)
            left == 0L -> -1
            else -> source.read(bytes, offset, minOf(left, length.toLong()).toInt()).also { if (it < 0) throw EOFException("the ZIP file ends too early") }
        }
        if (count < 0) {
            finish()
            return -1
        }
        if (packed == null) left -= count
        total += count
        crc.update(bytes, offset, count)
        return count
    }

    /** 压缩过的可以把大小和校验写在内容后面，前面那个标记有的工具不写 */
    private fun finish() {
        val done = checkNotNull(entry)
        isDone = true
        inflater?.let {
            source.giveBack(it.leftover())
            it.release()
        }
        inflater = null
        if (hasDescriptor) {
            var fields = Fields(source.need(12))
            if (fields.int(0) == DESCRIPTOR) {
                done.crc = fields.size(4)
                done.compressedSize = fields.size(8)
                fields = Fields(source.need(4))
                done.size = fields.size(0)
            } else {
                done.crc = fields.size(0)
                done.compressedSize = fields.size(4)
                done.size = fields.size(8)
            }
        }
        if (done.size != total) throw ZipException("invalid entry size (expected ${done.size} but got $total bytes)")
        if (done.crc != crc.value) throw ZipException("invalid entry CRC")
    }

    fun closeEntry() {
        val rest = ByteArray(8 * 1024)
        while (read(rest, 0, rest.size) >= 0) Unit
    }

    override fun close() {
        inflater?.release()
        inflater = null
        isDone = true
        source.close()
    }
}

/** 照末尾的目录随便读哪一项 */
class ZipFile(file: File) : Closeable {
    private val source = RandomAccessFile(file, "r")
    private val entries: Map<String, ZipEntry> = try {
        readDirectory()
    } catch (error: Exception) {
        source.close()
        throw error
    }

    private fun at(position: Long, count: Int): ByteArray = ByteArray(count).also {
        source.seek(position)
        source.readFully(it)
    }

    /** 末尾可能带着一段注释，最长六万多字节 */
    private fun readDirectory(): Map<String, ZipEntry> {
        val length = source.length()
        val tail = at(maxOf(0L, length - END_BYTES - 0xffff), minOf(length, END_BYTES + 0xffffL).toInt())
        val fields = Fields(tail)
        val end = (tail.size - END_BYTES downTo 0).firstOrNull { fields.int(it) == END } ?: throw ZipException("zip END header not found")
        val directory = at(fields.size(end + 16), fields.size(end + 12).toInt())
        val rows = Fields(directory)
        return buildMap {
            var position = 0
            while (position + CENTRAL_BYTES <= directory.size) {
                if (rows.int(position) != CENTRAL) throw ZipException("invalid CEN header")
                val name = position + CENTRAL_BYTES
                val entry = ZipEntry(nameOf(directory.copyOfRange(name, name + rows.short(position + 28))))
                entry.method = rows.short(position + 10)
                entry.crc = rows.size(position + 16)
                entry.compressedSize = rows.size(position + 20)
                entry.size = rows.size(position + 24)
                entry.offset = rows.size(position + 42)
                put(entry.name, entry)
                position = name + rows.short(position + 28) + rows.short(position + 30) + rows.short(position + 32)
            }
        }
    }

    fun getEntry(name: String): ZipEntry? = entries[name]

    fun getInputStream(entry: ZipEntry): InputStream {
        val header = Fields(at(entry.offset, LOCAL_BYTES))
        if (header.int(0) != LOCAL) throw ZipException("invalid LOC header")
        val content = at(entry.offset + LOCAL_BYTES + header.short(26) + header.short(28), entry.compressedSize.toInt())
        val stream = ByteArrayInputStream(content)
        return when (entry.method) {
            STORED -> stream
            DEFLATED -> RawInflaterStream(stream)
            else -> throw ZipException("unsupported compression method")
        }
    }

    override fun close() = source.close()
}
