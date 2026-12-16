package moe.ouom.neriplayer.core.player.audio.loudness

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessMeasurement
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessMeasurementSink
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * 逐曲响度测量的本地缓存: 内存里按最近使用排序, 超出上限淘汰最久没播的曲目
 * 写盘做了防抖, 播放线程上的回写只改内存
 */
internal class LoudnessMeasurementStore(
    private val file: File,
    private val scope: CoroutineScope,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val saveDebounceMs: Long = DEFAULT_SAVE_DEBOUNCE_MS
) : LoudnessMeasurementSink {
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, LoudnessMeasurement>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LoudnessMeasurement>): Boolean {
            return size > maxEntries
        }
    }
    private var saveJob: Job? = null

    fun get(trackKey: String): LoudnessMeasurement? = synchronized(lock) { entries[trackKey] }

    override fun onMeasured(trackKey: String, measurement: LoudnessMeasurement) {
        // writeUTF 上限 64 KB, 异常长的键直接跳过, 免得一条记录拖垮整次写盘
        if (trackKey.isBlank() || trackKey.length > MAX_KEY_LENGTH) return
        synchronized(lock) {
            if (!measurement.shouldReplace(entries[trackKey])) return
            entries[trackKey] = measurement
            scheduleSaveLocked()
        }
    }

    /** 启动时在 IO 线程调用; 加载完成前已经测到的新结果保留, 不被旧文件覆盖 */
    fun load() {
        val restored = readFile() ?: return
        synchronized(lock) {
            val measuredBeforeLoad = LinkedHashMap(entries)
            entries.clear()
            entries.putAll(restored)
            entries.putAll(measuredBeforeLoad)
        }
    }

    fun saveNow() {
        val snapshot = synchronized(lock) { entries.entries.map { it.key to it.value } }
        writeFile(snapshot)
    }

    private fun scheduleSaveLocked() {
        if (saveJob?.isActive == true) return
        saveJob = scope.launch {
            delay(saveDebounceMs)
            saveNow()
        }
    }

    private fun readFile(): Map<String, LoudnessMeasurement>? {
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                // 版本不符或文件损坏只影响首播的起始增益, 丢弃后会在播放中重新测得
                if (input.readInt() != FILE_VERSION) return null
                val count = input.readInt()
                if (count !in 0..MAX_FILE_ENTRIES) return null
                val restored = LinkedHashMap<String, LoudnessMeasurement>(count)
                repeat(count) {
                    val key = input.readUTF()
                    val measurement = LoudnessMeasurement(
                        rms = input.readFloat(),
                        peak = input.readFloat(),
                        durationSeconds = input.readFloat()
                    )
                    if (key.isNotBlank() && measurement.isUsable) restored[key] = measurement
                }
                restored
            }
        } catch (error: IOException) {
            NPLogger.w(TAG, "drop unreadable loudness cache: bytes=${file.length()}", error)
            null
        }
    }

    private fun writeFile(records: List<Pair<String, LoudnessMeasurement>>) {
        try {
            val parent = file.absoluteFile.parentFile ?: throw IOException("no parent for ${file.name}")
            parent.mkdirs()
            val temp = File(parent, "${file.name}.tmp")
            DataOutputStream(temp.outputStream().buffered()).use { output ->
                output.writeInt(FILE_VERSION)
                output.writeInt(records.size)
                records.forEach { (key, measurement) ->
                    output.writeUTF(key)
                    output.writeFloat(measurement.rms)
                    output.writeFloat(measurement.peak)
                    output.writeFloat(measurement.durationSeconds)
                }
            }
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) throw IOException("rename ${temp.name} failed")
            }
        } catch (error: IOException) {
            NPLogger.w(TAG, "write loudness cache failed: entries=${records.size}", error)
        }
    }

    companion object {
        private const val TAG = "NERI-Loudness"
        private const val FILE_VERSION = 1
        // 每条约百字节, 上限对应几百 KB, 足够覆盖常听曲库
        const val DEFAULT_MAX_ENTRIES = 4_000
        private const val MAX_FILE_ENTRIES = 100_000
        private const val MAX_KEY_LENGTH = 2_048
        const val DEFAULT_SAVE_DEBOUNCE_MS = 5_000L
    }
}
