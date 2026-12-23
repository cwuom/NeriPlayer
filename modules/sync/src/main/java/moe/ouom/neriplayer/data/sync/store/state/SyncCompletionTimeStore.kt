package moe.ouom.neriplayer.data.sync.store.state

import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure

internal class SyncCompletionTimeStore(
    private val preferences: SharedPreferences,
    private val changes: MutableStateFlow<Long>,
    private val configurationLock: Any,
    private val readCheckpoint: () -> Long
) {
    fun save(timestamp: Long) = synchronized(configurationLock) {
        preferences.edit { putLong(KEY_LAST_COMPLETED_SYNC_TIME, timestamp) }
        notifyChanged()
    }

    fun read(): Long = synchronized(configurationLock) {
        preferences.getLong(KEY_LAST_COMPLETED_SYNC_TIME, readCheckpoint())
    }

    fun saveMergeTime(key: String, timestamp: Long) = synchronized(configurationLock) {
        val current = playlistTimeMatches()
        preferences.edit {
            putLong(key, timestamp)
            if (current) putLong(KEY_PLAYLIST_TIME, timestamp)
        }
        notifyChanged()
    }

    // 旧版会推进同一目标的同步时间，但不知道如何更新歌单指纹
    private fun playlistTimeMatches(): Boolean =
        preferences.getLong(KEY_PLAYLIST_TIME, Long.MIN_VALUE) == readCheckpoint()

    fun playlistCheckpoint(target: () -> List<String>): String? = synchronized(configurationLock) {
        if (!playlistTimeMatches()) return null
        val owner = targetKey(target()) ?: return null
        if (preferences.getString(KEY_PLAYLIST_OWNER, null) != owner) return null
        preferences.getString(KEY_PLAYLIST_FINGERPRINTS, null)
    }

    fun savePlaylistCheckpoint(checkpoint: String, target: () -> List<String>) = synchronized(configurationLock) {
        val owner = targetKey(target()) ?: return@synchronized
        if (checkpoint == playlistCheckpoint(target)) return@synchronized
        preferences.edit {
            putString(KEY_PLAYLIST_FINGERPRINTS, checkpoint)
            putString(KEY_PLAYLIST_OWNER, owner)
            putLong(KEY_PLAYLIST_TIME, readCheckpoint())
        }
    }

    fun captureConfigurationGuard(): (() -> Unit) -> Boolean {
        val expectedGeneration = synchronized(configurationLock) { configurationGeneration() }
        return { write ->
            synchronized(configurationLock) {
                if (configurationGeneration() != expectedGeneration) {
                    NPLogger.w(TAG, "Sync metadata write skipped: configuration changed while syncing, captured=$expectedGeneration")
                    false
                } else {
                    write()
                    true
                }
            }
        }
    }

    fun editConfiguration(
        requirePersistence: Boolean = false,
        action: SharedPreferences.Editor.() -> Unit
    ) = synchronized(configurationLock) {
        val nextGeneration = configurationGeneration() + 1L
        val editor = preferences.edit().apply {
            action()
            // clear() 也会清除代次，必须在配置编辑后保存新代次
            putLong(KEY_CONFIGURATION_GENERATION, nextGeneration)
        }
        NPLogger.i(TAG, "Sync configuration edited: generation=$nextGeneration, requirePersistence=$requirePersistence")
        if (requirePersistence) {
            commitOrRestore(editor)
        } else {
            editor.apply()
        }
    }

    /** 写盘失败时系统仍把新值留在内存里，不退回去的话，后台同步会拿着没保存成功的地址和密码继续跑 */
    private fun commitOrRestore(editor: SharedPreferences.Editor) {
        val previous = preferences.all
        try {
            if (!editor.commit()) throw IOException("Failed to persist sync configuration")
        } catch (error: IOException) {
            runCatching { preferences.edit { restoreValues(previous) } }
                .logFailure(TAG) { "Rejected sync configuration could not be rolled back" }
            throw error
        }
    }

    // 两个代次只增不减，退回去会让已经作废的快照重新生效
    private fun SharedPreferences.Editor.restoreValues(previous: Map<String, *>) {
        val versions = setOf(KEY_CONFIGURATION_GENERATION, KEY_SYNC_MUTATION_VERSION)
        (preferences.all.keys - previous.keys - versions).forEach(::remove)
        (previous - versions).forEach { (key, value) -> putValue(key, value) }
    }

    private fun SharedPreferences.Editor.putValue(key: String, value: Any?) {
        when (value) {
            is String -> putString(key, value)
            is Long -> putLong(key, value)
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
        }
    }

    /**
     * 合并检查点和远端版本只属于写入它们的目标，配置其他目标时必须与新目标在同一次提交中清除；
     * 清空目标不改变归属，恢复回原目标时检查点仍然有效
     */
    fun editTarget(
        storedTarget: () -> List<String>,
        nextTarget: List<String>,
        checkpointKeys: List<String>,
        requirePersistence: Boolean = false,
        action: SharedPreferences.Editor.() -> Unit
    ) {
        val targetChanged = synchronized(configurationLock) {
            val owner = preferences.getString(KEY_CHECKPOINT_TARGET, null) ?: targetKey(storedTarget())
            val next = targetKey(nextTarget)
            val changed = isOtherTarget(owner, next)
            editConfiguration(requirePersistence) {
                if (changed) {
                    checkpointKeys.forEach { remove(it) }
                    clear(this)
                }
                (next ?: owner)?.let { putString(KEY_CHECKPOINT_TARGET, it) }
                action()
            }
            changed
        }
        if (targetChanged) {
            NPLogger.i(TAG, "Sync target changed, merge checkpoints cleared")
            notifyChanged()
        }
    }

    private fun isOtherTarget(owner: String?, next: String?): Boolean = owner != null && next != null && owner != next

    private fun targetKey(target: List<String>): String? =
        if (target.all { it.isEmpty() }) null else target.joinToString("") { "${it.length}:$it" }

    private fun configurationGeneration(): Long = preferences.getLong(KEY_CONFIGURATION_GENERATION, 0L)

    fun observe(): Flow<Long> = changes.map { read() }.distinctUntilChanged()

    fun clear(editor: SharedPreferences.Editor) {
        editor.remove(KEY_LAST_COMPLETED_SYNC_TIME)
        editor.remove(KEY_PLAYLIST_FINGERPRINTS)
        editor.remove(KEY_PLAYLIST_OWNER)
        editor.remove(KEY_PLAYLIST_TIME)
        editor.remove(KEY_CHECKPOINT_TARGET)
    }

    fun notifyChanged() {
        // 加密偏好可能由不同包装实例访问，共享通知只触发各观察者重读自己的存储
        changes.update { it + 1L }
    }

    private companion object {
        const val TAG = "NERI-SyncCompletionTime"
        const val KEY_LAST_COMPLETED_SYNC_TIME = "last_completed_sync_time"
        const val KEY_PLAYLIST_FINGERPRINTS = "sync_playlist_fingerprints"
        const val KEY_PLAYLIST_TIME = "sync_playlist_checkpoint_time"
        const val KEY_PLAYLIST_OWNER = "sync_playlist_checkpoint_owner"
        const val KEY_CHECKPOINT_TARGET = "sync_checkpoint_target"
    }
}
