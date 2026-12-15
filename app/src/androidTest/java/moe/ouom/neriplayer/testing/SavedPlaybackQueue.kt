package moe.ouom.neriplayer.testing

import android.content.Context
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.persistence.PlaybackQueueRoomStore
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.playback.PersistedState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal data class SavedPlaybackQueue(
    private val roomPrimary: Boolean,
    private val state: PersistedState?,
    val legacy: Map<String, ByteArray?>,
    private val timeoutMs: Long
) {
    suspend fun restore(context: Context, onWriterBarrierReached: () -> Unit = {}) {
        onWriterBarrierReached()
        // release 只取消旧写入，恢复和校验前仍需等同步 I/O 退出
        withTimeout(timeoutMs) {
            persistenceWriterMutex().withLock {
                val store = PlaybackQueueRoomStore(NeriUserDataDatabase.getInstance(context))
                if (roomPrimary && state != null) store.replaceSnapshot(state) else store.clear()
                legacy.forEach { (name, bytes) ->
                    val file = File(context.filesDir, name)
                    if (bytes != null) file.writeBytes(bytes) else check(!file.exists() || file.delete())
                }
                if (!roomPrimary) store.markLegacyJsonPrimary(System.currentTimeMillis())
                assertRestored(context, store)
            }
        }
    }

    private suspend fun assertRestored(context: Context, store: PlaybackQueueRoomStore) {
        assertEquals("the fixture must restore the original queue storage owner", roomPrimary, store.isRoomPrimary())
        assertEquals("the fixture must restore the original persisted queue", state, store.readIfRoomPrimary())
        legacy.forEach { (name, bytes) ->
            val file = File(context.filesDir, name)
            if (bytes == null) {
                assertFalse("the fixture must remove its legacy queue file: $name", file.exists())
            } else {
                assertTrue("the original legacy queue file must remain: $name", file.exists())
                assertArrayEquals("the fixture must restore legacy queue bytes: $name", bytes, file.readBytes())
            }
        }
    }

    companion object {
        private val QueueFiles = listOf("last_playlist.json", "last_playback_state.json")

        suspend fun read(context: Context, timeoutMs: Long): SavedPlaybackQueue = withTimeout(timeoutMs) {
            persistenceWriterMutex().withLock {
                val store = PlaybackQueueRoomStore(NeriUserDataDatabase.getInstance(context))
                SavedPlaybackQueue(
                    store.isRoomPrimary(),
                    store.readIfRoomPrimary(),
                    QueueFiles.associateWith { File(context.filesDir, it).takeIf(File::exists)?.readBytes() },
                    timeoutMs
                )
            }
        }

        fun persistenceWriterMutex(): Mutex {
            val coordinator = PlayerManager::class.java.getDeclaredField("statePersistenceCoordinator")
                .apply { isAccessible = true }.get(PlayerManager)
            val mutex = coordinator.javaClass.getDeclaredField("writerMutex").apply { isAccessible = true }
                .get(coordinator)
            return checkNotNull(mutex as? Mutex)
        }
    }
}
