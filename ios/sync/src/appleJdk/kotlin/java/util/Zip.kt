@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.util.zip

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.checkRange
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.crc32
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2_
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream

private const val ZLIB_WINDOW = 15
private const val GZIP_WINDOW = ZLIB_WINDOW + 16
private const val BUFFER = 32 * 1024

class ZipException(message: String) : IOException(message)

class CRC32 {
    var value: Long = 0L
        private set

    fun reset() { value = 0L }
    fun update(bytes: ByteArray) = update(bytes, 0, bytes.size)

    fun update(bytes: ByteArray, offset: Int, length: Int) {
        checkRange(bytes, offset, length)
        if (length == 0) return
        value = bytes.usePinned { crc32(value.convert(), it.addressOf(offset).reinterpret(), length.convert()).toLong() }
    }
}

class GZIPInputStream(source: InputStream) : ZlibInputStream(source, GZIP_WINDOW)

class InflaterInputStream(source: InputStream) : ZlibInputStream(source, ZLIB_WINDOW)

/** 两种压缩流只差一个窗口参数 */
sealed class ZlibInputStream(private val source: InputStream, window: Int) : InputStream() {
    private val stream = nativeHeap.alloc<z_stream>()
    private val input = ByteArray(BUFFER)
    private var pending = 0
    private var position = 0
    private var finished = false
    private var closed = false
    private val single = ByteArray(1)

    init {
        stream.zalloc = null
        stream.zfree = null
        stream.opaque = null
        stream.avail_in = 0u
        stream.next_in = null
        if (inflateInit2_(stream.ptr, window, ZLIB_VERSION, sizeOf<z_stream>().toInt()) != Z_OK) throw ZipException("zlib is unavailable")
    }

    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        checkRange(bytes, offset, length)
        if (closed) throw IOException("stream is closed")
        if (length == 0) return 0
        while (!finished) {
            if (pending == 0) {
                position = 0
                pending = source.read(input, 0, input.size)
                if (pending <= 0) throw EOFException("Unexpected end of ZLIB input stream")
            }
            val produced = step(bytes, offset, length)
            if (produced > 0) return produced
        }
        return -1
    }

    private fun step(bytes: ByteArray, offset: Int, length: Int): Int = input.usePinned { source ->
        bytes.usePinned { target ->
            stream.next_in = source.addressOf(position).reinterpret()
            stream.avail_in = pending.convert()
            stream.next_out = target.addressOf(offset).reinterpret()
            stream.avail_out = length.convert()
            val result = inflate(stream.ptr, Z_NO_FLUSH)
            position += pending - stream.avail_in.toInt()
            pending = stream.avail_in.toInt()
            when (result) {
                Z_STREAM_END -> finished = true
                Z_OK, Z_BUF_ERROR -> Unit
                else -> throw ZipException("invalid compressed data")
            }
            length - stream.avail_out.toInt()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        inflateEnd(stream.ptr)
        nativeHeap.free(stream)
        source.close()
    }
}

class GZIPOutputStream(private val target: OutputStream) : OutputStream() {
    private val stream = nativeHeap.alloc<z_stream>()
    private val output = ByteArray(BUFFER)
    private var closed = false

    init {
        stream.zalloc = null
        stream.zfree = null
        stream.opaque = null
        val result = deflateInit2_(stream.ptr, Z_DEFAULT_COMPRESSION, Z_DEFLATED, GZIP_WINDOW, 8, Z_DEFAULT_STRATEGY, ZLIB_VERSION, sizeOf<z_stream>().toInt())
        if (result != Z_OK) throw ZipException("gzip is unavailable")
    }

    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkRange(bytes, offset, length)
        if (length > 0) run(bytes, offset, length, Z_NO_FLUSH)
    }

    private fun run(bytes: ByteArray, offset: Int, length: Int, mode: Int) = bytes.usePinned { source ->
        stream.next_in = if (length > 0) source.addressOf(offset).reinterpret() else null
        stream.avail_in = length.convert()
        do {
            val (result, produced) = output.usePinned { buffer ->
                stream.next_out = buffer.addressOf(0).reinterpret()
                stream.avail_out = output.size.convert()
                deflate(stream.ptr, mode) to output.size - stream.avail_out.toInt()
            }
            if (produced > 0) target.write(output, 0, produced)
            if (result == Z_STREAM_END) break
            if (result != Z_OK && result != Z_BUF_ERROR) throw ZipException("gzip failed")
        } while (stream.avail_out == 0u || (mode == Z_FINISH))
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            run(ByteArray(1), 0, 0, Z_FINISH)
            target.flush()
        } finally {
            deflateEnd(stream.ptr)
            nativeHeap.free(stream)
            target.close()
        }
    }
}
