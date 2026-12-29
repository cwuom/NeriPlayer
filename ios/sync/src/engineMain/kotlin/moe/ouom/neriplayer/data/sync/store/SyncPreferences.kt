package moe.ouom.neriplayer.data.sync.store

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.logging.NPLogger

/** 令牌和密码单独存进系统钥匙串，绝不写进普通文件 */
interface SyncSecrets {
    fun read(name: String): String?
    fun write(name: String, value: String?)
}

/** 凭据和 [save] 要存的地址要么都换掉，要么都不变 */
internal inline fun SyncSecrets.replace(name: String, value: String?, save: () -> Unit) {
    val old = read(name)
    try {
        write(name, value)
        // 钥匙串写不进去时不会报错，读回来看一眼
        if (read(name) != value) throw IOException("The credential could not be saved")
        save()
    } catch (error: Exception) {
        write(name, old)
        throw error
    }
}

/** 整份替换，写到一半断电仍是上一份 */
internal fun File.replaceText(text: String) {
    parentFile?.mkdirs()
    val staged = File("$path.tmp")
    FileOutputStream(staged).use { output ->
        output.write(text.toByteArray(Charsets.UTF_8))
        output.fd.sync()
    }
    if (!staged.renameTo(this)) throw IOException("Failed to replace $name")
}

/** 一个同步目标的进度记录 */
internal class SyncPreferences(private val file: File) {
    private val lock = Any()
    private var values: Map<String, String> = load()

    private fun load(): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return try {
            Json.decodeFromString(serializer, String(file.readBytes(), Charsets.UTF_8))
        } catch (error: Exception) {
            // 进度丢了只会多下载一次；读错的进度会让合并把远端数据当成已删除
            NPLogger.w("SyncPreferences", "Sync progress is unreadable, starting over", error)
            emptyMap()
        }
    }

    fun string(key: String): String? = synchronized(lock) { values[key] }

    fun long(key: String, fallback: Long = 0L): Long = string(key)?.toLongOrNull() ?: fallback

    fun boolean(key: String, fallback: Boolean): Boolean = string(key)?.toBooleanStrictOrNull() ?: fallback

    /** 值为 null 时删除 */
    fun put(vararg changes: Pair<String, Any?>) = edit { current ->
        changes.forEach { (key, value) -> if (value == null) current.remove(key) else current[key] = value.toString() }
    }

    fun edit(change: (MutableMap<String, String>) -> Unit) = synchronized(lock) {
        val next = values.toMutableMap().also(change)
        if (next == values) return@synchronized
        save(next)
        values = next
    }

    private fun save(next: Map<String, String>) = file.replaceText(Json.encodeToString(serializer, next))

    private companion object {
        val serializer = MapSerializer(String.serializer(), String.serializer())
    }
}

/**
 * 两种同步目标共有的进度。
 *
 * 地址换成另一个目标时必须清掉旧进度，否则会拿旧目标的基线去合并新目标的数据
 */
abstract class SyncTargetStore internal constructor(internal val preferences: SyncPreferences) {
    private val lock = Any()

    /** 组成目标身份的几个字段，全为空表示还没配置 */
    protected abstract fun target(): List<String>

    /** [automatic] 和地址一起写进去，中途断了也不会多出一个自己同步起来的目标。为 null 时开关保持原样 */
    protected fun changeTarget(next: List<String>, automatic: Boolean? = null, save: (MutableMap<String, String>) -> Unit) = synchronized(lock) {
        preferences.edit { values ->
            if (values[KEY_TARGET] != targetKey(next)) TARGET_KEYS.forEach(values::remove)
            save(values)
            if (automatic != null) values[KEY_AUTO] = automatic.toString()
            values[KEY_TARGET] = targetKey(next)
            values[KEY_GENERATION] = (preferences.long(KEY_GENERATION) + 1L).toString()
        }
    }

    /** 配置改过之后，还在跑的旧任务不能再写进度 */
    fun captureSyncMetadataGuard(): (() -> Unit) -> Boolean {
        val captured = preferences.long(KEY_GENERATION)
        return { write ->
            synchronized(lock) {
                val current = preferences.long(KEY_GENERATION) == captured
                if (current) write()
                current
            }
        }
    }

    fun getLastSyncTime(): Long = preferences.long(KEY_LAST_SYNC)

    fun saveLastSyncTime(timestamp: Long) = preferences.put(KEY_LAST_SYNC to timestamp)

    fun getLastCompletedSyncTime(): Long = preferences.long(KEY_COMPLETED)

    fun saveLastCompletedSyncTime(timestamp: Long) = preferences.put(KEY_COMPLETED to timestamp)

    fun playlistCheckpoint(): String? =
        if (preferences.string(KEY_TARGET) == targetKey(target())) preferences.string(KEY_CHECKPOINT) else null

    fun savePlaylistCheckpoint(checkpoint: String) = preferences.put(KEY_CHECKPOINT to checkpoint)

    fun isAutoSyncEnabled(): Boolean = preferences.boolean(KEY_AUTO, true)

    fun setAutoSyncEnabled(enabled: Boolean) = preferences.put(KEY_AUTO to enabled)

    private fun targetKey(target: List<String>): String = target.joinToString("") { "${it.length}:$it" }

    internal companion object {
        private const val KEY_TARGET = "target"
        private const val KEY_GENERATION = "generation"
        private const val KEY_LAST_SYNC = "last_sync_time"
        private const val KEY_COMPLETED = "last_completed_sync_time"
        private const val KEY_CHECKPOINT = "playlist_checkpoint"
        private const val KEY_AUTO = "auto_sync"
        const val KEY_REMOTE_VERSION = "remote_version"
        private val TARGET_KEYS = listOf(KEY_LAST_SYNC, KEY_COMPLETED, KEY_CHECKPOINT, KEY_REMOTE_VERSION)
    }
}
