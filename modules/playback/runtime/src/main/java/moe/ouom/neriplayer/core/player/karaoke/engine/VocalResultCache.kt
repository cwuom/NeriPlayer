package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.util.UnstableApi
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

private const val EXTENSION = ".vocal"
private const val MEGABYTE = 1024L * 1024L
private const val MIN_LIMIT_BYTES = 256 * MEGABYTE
private const val MAX_LIMIT_BYTES = 1024 * MEGABYTE

/** 最多用掉剩余空间的几分之一 */
private const val FREE_SPACE_SHARE = 32
private const val DEFAULT_RESERVED_BYTES = 1024 * MEGABYTE
private const val KEY_BYTES = 20

/** 存得越多，重播时越省电；存储空间紧张的手机上少存一些 */
internal fun vocalCacheLimit(freeBytes: Long): Long =
    (freeBytes / FREE_SPACE_SHARE).coerceIn(MIN_LIMIT_BYTES, MAX_LIMIT_BYTES)

/** 保存算过的窗口，重播时直接取用 */
internal interface VocalResultStore {
    /** 还没有存过任何结果时为 false，这时不必为了查找而推迟载入模型 */
    val hasResults: Boolean

    /** 把以前算好的人声写进 target 的前 frames 帧；没有存过时返回 false */
    fun load(key: String, target: FloatArray, frames: Int): Boolean

    /**
     * 算一个窗口要花时间，期间用户可能关掉保存并清空结果，所以写入时再用 [stillWanted] 问一次
     * 询问和写入都在清空所用的锁里，关闭之后不会再留下文件
     */
    fun save(key: String, samples: FloatArray, frames: Int, stillWanted: () -> Boolean = { true })
}

/** 不保存任何结果 */
internal object NoVocalResults : VocalResultStore {
    override val hasResults: Boolean = false
    override fun load(key: String, target: FloatArray, frames: Int): Boolean = false
    override fun save(key: String, samples: FloatArray, frames: Int, stillWanted: () -> Boolean) = Unit
}

/**
 * 窗口内容的指纹：原始 PCM、格式、模型文件和频谱布局都相同，分离结果才相同
 * 不需要知道正在播放哪首歌，也不会在本地留下歌曲信息；任何一个采样不同都不会用错结果
 */
@UnstableApi
internal fun vocalResultKey(
    model: KaraokeModelSpec,
    format: KaraokePcmFormat,
    work: KaraokeWork,
    scratch: ByteArray
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    // 模型的文件名里带有内容的校验值，换了权重就不会再用旧结果
    digest.update(model.file.name.toByteArray())
    // 加速处理器用的权重单独发布，算出的结果也和 CPU 版略有不同，各存各的
    model.accelerated?.let {
        digest.update(it.file.name.toByteArray())
        // 骁龙 NPU 的结果在有其他运行库之前就存下了，名字不能变
        if (it.runtime.family != KaraokeNpuCatalog.FIRST_RUNTIME_ID) digest.update(it.runtime.family.toByteArray())
    }
    // 布局随清单下发，同一个模型文件也可能换布局
    val layout = model.layout.at(format.modelSampleRate)
    val shape = intArrayOf(
        format.sampleRate, format.channelCount, format.encoding, work.step.validFrames,
        layout.fftSize, layout.hop, layout.bins, layout.frames
    )
    digest.update(ByteBuffer.allocate(shape.size * Int.SIZE_BYTES).also { it.asIntBuffer().put(shape) }.array())
    digest.update(scratch, 0, work.sourceFrames * format.frameBytes)
    return digest.digest().take(KEY_BYTES).joinToString("") { "%02x".format(it) }
}

/**
 * 放在缓存目录里的分离结果，总大小有上限，超出时先删最久没用过的
 * 读写都在推理线程，清空在后台线程，两边用同一把锁
 */
internal class VocalResultCache(
    private val directory: File,
    private val limitBytes: (Long) -> Long = ::vocalCacheLimit,
    /** 剩余存储空间少于这么多时不再写入 */
    private val reservedBytes: Long = DEFAULT_RESERVED_BYTES,
    private val usableSpace: () -> Long = { directory.usableSpace }
) : VocalResultStore {
    private var index: LinkedHashMap<String, Long>? = null
    private var totalBytes = 0L

    override val hasResults: Boolean
        @Synchronized get() = withStorage(false) { entries().isNotEmpty() }

    @Synchronized
    override fun load(key: String, target: FloatArray, frames: Int): Boolean = withStorage(false) {
        if (frames !in 1..target.size / MODEL_CHANNELS) return false
        val size = entries().remove(key) ?: return false
        val file = fileOf(key)
        val usable = try {
            readWindow(file, size, target, frames)
        } catch (_: IOException) {
            // 系统清理缓存时会直接删掉文件
            false
        }
        if (usable) {
            entries()[key] = size
            file.setLastModified(System.currentTimeMillis())
        } else {
            totalBytes -= size
            file.delete()
        }
        usable
    }

    private fun readWindow(file: File, size: Long, target: FloatArray, frames: Int): Boolean {
        if (!VocalPacker.fitsWindow(size, frames, target.size)) return false
        // 索引建立后文件可能被清理或改写，分配和实际读取都不能超过一窗的上限
        return file.inputStream().use { input ->
            if (input.channel.size() != size) return false
            val packed = ByteArray(size.toInt())
            DataInputStream(input).readFully(packed)
            input.read() == -1 && VocalPacker.unpack(packed, target, frames)
        }
    }

    @Synchronized
    override fun save(key: String, samples: FloatArray, frames: Int, stillWanted: () -> Boolean): Unit = withStorage(Unit) {
        if (!stillWanted()) return
        val packed = VocalPacker.pack(samples, frames) ?: return
        directory.mkdirs()
        if (key in entries() || usableSpace() < reservedBytes + packed.size) return
        val temporary = File(directory, "$key.tmp")
        try {
            temporary.writeBytes(packed)
            if (!stillWanted()) {
                temporary.delete()
                return
            }
            if (!temporary.renameTo(fileOf(key))) throw IOException("cannot store result")
        } catch (_: IOException) {
            temporary.delete()
            return
        }
        entries()[key] = packed.size.toLong()
        totalBytes += packed.size
        trim()
    }

    /** 清空在后台排队，轮到时用户可能又打开了保存；在锁里用 [wantedAgain] 再问一次，免得删掉新存的结果 */
    @Synchronized
    fun clear(wantedAgain: () -> Boolean = { false }): Unit = withStorage(Unit) {
        if (wantedAgain()) return
        directory.deleteRecursively()
        index = null
        totalBytes = 0L
    }

    // 存储暂不可用时下次重建索引，不能把缓存故障当作分离模型故障
    private inline fun <T> withStorage(fallback: T, block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        index = null
        fallback
    } catch (_: SecurityException) {
        index = null
        fallback
    }

    // 从旧到新排列；第一次用到时才读目录
    private fun entries(): LinkedHashMap<String, Long> = index ?: LinkedHashMap<String, Long>().also { found ->
        val (stored, unfinished) = directory.listFiles().orEmpty().partition { it.name.endsWith(EXTENSION) }
        // 写到一半进程就结束时留下的临时文件，不删就一直占着空间又不计入上限
        unfinished.forEach(File::delete)
        stored.sortedBy(File::lastModified).forEach { found[it.name.removeSuffix(EXTENSION)] = it.length() }
        totalBytes = found.values.sum()
        index = found
    }

    private fun trim() {
        // 已经存下的部分也算作可用空间，否则存得越多上限反而越小
        val limit = limitBytes(usableSpace() + totalBytes)
        val oldest = entries().entries.iterator()
        while (totalBytes > limit && oldest.hasNext()) {
            val (key, size) = oldest.next()
            fileOf(key).delete()
            totalBytes -= size
            oldest.remove()
        }
    }

    private fun fileOf(key: String): File = File(directory, key + EXTENSION)
}
