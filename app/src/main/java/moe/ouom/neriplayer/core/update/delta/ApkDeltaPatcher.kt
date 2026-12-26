package moe.ouom.neriplayer.core.update.delta

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Rebuilds a signed APK from the installed APK and an NPDELTA1 patch.
 * The result is only accepted when its SHA-256 equals the target recorded in the patch.
 */
internal class ApkDeltaPatcher(private val bufferSize: Int = 64 * 1024) {

    fun apply(
        base: File,
        patch: File,
        output: File,
        workDir: File,
        onProgress: (Float) -> Unit = {}
    ) {
        workDir.mkdirs()
        var oldBlob: File? = null
        try {
            val plan = ApkDeltaPatchFile.read(patch)
            if (base.length() != plan.base.size || sha256(base) != plan.base.sha256) {
                throw ApkDeltaException("Patch was built for a different base APK")
            }
            onProgress(BASE_VERIFIED)
            oldBlob = File.createTempFile("delta-base", ".blob", workDir)
            expandBase(base, plan.oldInflate, oldBlob) { fraction ->
                onProgress(BASE_VERIFIED + (BASE_EXPANDED - BASE_VERIFIED) * fraction)
            }
            onProgress(BASE_EXPANDED)
            val digest = MessageDigest.getInstance("SHA-256")
            RecompressingOutputStream(
                CappedOutputStream(DigestOutputStream(BufferedOutputStream(output.outputStream(), bufferSize), digest), plan.target.size),
                plan.newDeflate,
                bufferSize
            ).use { sink ->
                bspatch(oldBlob, patch, plan, sink) { fraction ->
                    onProgress(BASE_EXPANDED + (1f - BASE_EXPANDED) * fraction)
                }
                sink.finishPlan()
            }
            if (output.length() != plan.target.size || digest.digest().toHex() != plan.target.sha256) {
                throw ApkDeltaException("Patched APK does not match the target checksum")
            }
        } catch (error: Throwable) {
            output.delete()
            throw error
        } finally {
            oldBlob?.delete()
        }
    }

    /** 每展开一个条目报告一次进度，调用方借此在展开阶段也能及时响应取消 */
    private fun expandBase(base: File, ranges: List<InflateRange>, destination: File, onProgress: (Float) -> Unit) {
        FileInputStream(base).buffered(bufferSize).use { input ->
            BufferedOutputStream(destination.outputStream(), bufferSize).use { sink ->
                var position = 0L
                ranges.forEachIndexed { index, range ->
                    onProgress(index.toFloat() / ranges.size)
                    copyExactly(input, range.offset - position, sink)
                    inflateExactly(input, range, sink)
                    position = range.offset + range.compressedSize
                }
                input.copyTo(sink, bufferSize)
            }
        }
    }

    private fun inflateExactly(input: InputStream, range: InflateRange, sink: OutputStream) {
        val inflater = Inflater(true)
        val compressed = ByteArray(bufferSize)
        val plain = ByteArray(bufferSize)
        var unread = range.compressedSize
        var produced = 0L
        try {
            while (!inflater.finished()) {
                val count = inflater.inflate(plain)
                if (count > 0) {
                    produced += count
                    if (produced > range.uncompressedSize) throw ApkDeltaException("Base APK entry is larger than recorded")
                    sink.write(plain, 0, count)
                    continue
                }
                if (inflater.finished()) break
                // 输出缓冲写满时 zlib 可能已读完输入但仍压着待输出数据，此时 needsInput 也为真，
                // 所以只在 inflate 产不出数据时才补输入，和 InflaterInputStream 一致
                if (!inflater.needsInput()) throw ApkDeltaException("Base APK entry is corrupt")
                if (unread == 0L) throw ApkDeltaException("Base APK entry ends early")
                val read = input.read(compressed, 0, minOf(unread, compressed.size.toLong()).toInt())
                if (read < 0) throw EOFException("Base APK ends inside an entry")
                inflater.setInput(compressed, 0, read)
                unread -= read
            }
            if (produced != range.uncompressedSize || unread != 0L || inflater.remaining != 0) {
                throw ApkDeltaException("Base APK entry does not match the patch plan")
            }
        } catch (error: DataFormatException) {
            throw ApkDeltaException("Base APK entry is corrupt", error)
        } finally {
            inflater.end()
        }
    }

    private fun bspatch(
        oldBlob: File,
        patch: File,
        plan: ApkDeltaPatchFile,
        sink: OutputStream,
        onProgress: (Float) -> Unit
    ) {
        val buffers = PatchBuffers(bufferSize)
        RandomAccessFile(oldBlob, "r").use { old ->
            openStream(patch, plan.controlOffset, plan.controlLength).use { controlStream ->
                openStream(patch, plan.diffOffset, plan.diffLength).use { diff ->
                    openStream(patch, plan.extraOffset, plan.extraLength).use { extra ->
                        val control = DataInputStream(controlStream)
                        val total = plan.newBlobSize
                        var newPosition = 0L
                        var oldPosition = 0L
                        var reported = 0f
                        while (newPosition < total) {
                            val copyLength = java.lang.Long.reverseBytes(control.readLong())
                            val extraLength = java.lang.Long.reverseBytes(control.readLong())
                            val seek = java.lang.Long.reverseBytes(control.readLong())
                            if (copyLength !in 0..(total - newPosition) ||
                                extraLength !in 0..(total - newPosition - copyLength)
                            ) {
                                throw ApkDeltaException("Patch control data runs past the target")
                            }
                            addOldBytes(old, oldPosition, copyLength, diff, sink, buffers)
                            copyExactly(extra, extraLength, sink, buffers.diff)
                            newPosition += copyLength + extraLength
                            oldPosition += copyLength + seek
                            val fraction = newPosition.toFloat() / total
                            if (fraction - reported >= PROGRESS_STEP) {
                                reported = fraction
                                onProgress(fraction)
                            }
                        }
                        if (control.read() != -1 || diff.read() != -1 || extra.read() != -1) {
                            throw ApkDeltaException("Patch streams have unused data")
                        }
                    }
                }
            }
        }
    }

    /** bspatch 语义：输出 = diff + old，落在旧数据范围外的旧字节按 0 计 */
    private fun addOldBytes(
        old: RandomAccessFile,
        start: Long,
        length: Long,
        diff: InputStream,
        sink: OutputStream,
        buffers: PatchBuffers
    ) {
        val oldLength = old.length()
        var done = 0L
        while (done < length) {
            val count = minOf(length - done, bufferSize.toLong()).toInt()
            readFully(diff, buffers.diff, count)
            buffers.old.fill(0, 0, count)
            val chunkStart = start + done
            val from = maxOf(chunkStart, 0L)
            val to = minOf(chunkStart + count, oldLength)
            if (to > from) {
                old.seek(from)
                old.readFully(buffers.old, (from - chunkStart).toInt(), (to - from).toInt())
            }
            for (index in 0 until count) {
                buffers.diff[index] = (buffers.diff[index] + buffers.old[index]).toByte()
            }
            sink.write(buffers.diff, 0, count)
            done += count
        }
    }

    private fun openStream(patch: File, offset: Long, length: Long): InputStream {
        val raw = FileInputStream(patch)
        raw.channel.position(offset)
        val inflater = Inflater(true)
        // 自带的 Inflater 不会被 InflaterInputStream.close() 释放，关闭时手动 end 掉原生 zlib 状态
        return object : InflaterInputStream(BoundedInputStream(raw, length), inflater, bufferSize) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    inflater.end()
                }
            }
        }
    }

    private fun copyExactly(
        input: InputStream,
        length: Long,
        sink: OutputStream,
        buffer: ByteArray = ByteArray(bufferSize)
    ) {
        var remaining = length
        while (remaining > 0) {
            val count = minOf(remaining, buffer.size.toLong()).toInt()
            readFully(input, buffer, count)
            sink.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val count = input.read(buffer, offset, length - offset)
            if (count < 0) throw ApkDeltaException("Patch stream is truncated")
            offset += count
        }
    }

    private class PatchBuffers(size: Int) {
        val diff = ByteArray(size)
        val old = ByteArray(size)
    }

    private class BoundedInputStream(private val source: InputStream, private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            return source.read().also { if (it >= 0) remaining-- }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0) return -1
            val count = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (count > 0) remaining -= count
            return count
        }

        override fun close() = source.close()
    }

    companion object {
        private const val BASE_VERIFIED = 0.1f
        private const val BASE_EXPANDED = 0.25f
        private const val PROGRESS_STEP = 0.01f

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().toHex()
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}

/** 补丁可能经过代理，写出的内容一超过目标大小就停，不能等写满磁盘才发现不对 */
private class CappedOutputStream(private val sink: OutputStream, private var left: Long) : OutputStream() {
    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length > left) throw ApkDeltaException("Patched APK is larger than the target")
        sink.write(bytes, offset, length)
        left -= length
    }

    override fun flush() = sink.flush()

    override fun close() = sink.close()
}
