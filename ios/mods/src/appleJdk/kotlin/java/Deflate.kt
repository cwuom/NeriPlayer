@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.util.zip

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
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.deflateEnd
import platform.zlib.deflateInit_
import platform.zlib.inflateEnd
import platform.zlib.inflateInit_
import platform.zlib.z_stream

class DataFormatException(message: String) : Exception(message)

/** 一次给全输入、分几次取输出 */
sealed class ZlibCodec {
    private val stream = nativeHeap.alloc<z_stream>().apply {
        zalloc = null
        zfree = null
        opaque = null
        next_in = null
        avail_in = 0u
    }
    private var input = ByteArray(0)
    private var position = 0
    private var ended = false
    private var done = false

    init {
        check(open(stream) == Z_OK) { "zlib is unavailable" }
    }

    protected abstract fun open(stream: z_stream): Int
    protected abstract fun step(stream: z_stream): Int
    protected abstract fun close(stream: z_stream)

    fun setInput(data: ByteArray) {
        input = data
        position = 0
    }

    fun finished(): Boolean = done

    protected fun run(output: ByteArray): Int {
        if (done || output.isEmpty()) return 0
        return output.usePinned { target ->
            stream.next_out = target.addressOf(0).reinterpret()
            stream.avail_out = output.size.convert()
            val left = input.size - position
            val result = if (left == 0) step(stream) else input.usePinned { source ->
                stream.next_in = source.addressOf(position).reinterpret()
                stream.avail_in = left.convert()
                step(stream)
            }
            position = input.size - stream.avail_in.toInt()
            stream.next_in = null
            when (result) {
                Z_STREAM_END -> done = true
                Z_OK, Z_BUF_ERROR -> Unit
                else -> throw DataFormatException("invalid compressed data")
            }
            output.size - stream.avail_out.toInt()
        }
    }

    fun end() {
        if (ended) return
        ended = true
        close(stream)
        nativeHeap.free(stream)
    }
}

class Deflater : ZlibCodec() {
    fun finish() = Unit
    fun deflate(output: ByteArray): Int = run(output)

    override fun open(stream: z_stream): Int = deflateInit_(stream.ptr, Z_DEFAULT_COMPRESSION, ZLIB_VERSION, sizeOf<z_stream>().toInt())
    override fun step(stream: z_stream): Int = platform.zlib.deflate(stream.ptr, Z_FINISH)
    override fun close(stream: z_stream) { deflateEnd(stream.ptr) }
}

class Inflater : ZlibCodec() {
    fun inflate(output: ByteArray): Int = run(output)

    override fun open(stream: z_stream): Int = inflateInit_(stream.ptr, ZLIB_VERSION, sizeOf<z_stream>().toInt())
    override fun step(stream: z_stream): Int = platform.zlib.inflate(stream.ptr, Z_NO_FLUSH)
    override fun close(stream: z_stream) { inflateEnd(stream.ptr) }
}
