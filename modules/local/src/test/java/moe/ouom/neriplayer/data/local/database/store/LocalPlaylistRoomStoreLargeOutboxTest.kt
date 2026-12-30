package moe.ouom.neriplayer.data.local.database.store

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutation
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutationOutbox
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalPlaylistRoomStoreLargeOutboxTest {
    @Test
    fun `removing ten thousand songs at once can still be read back after a restart`() = runTest {
        val removal = removalOf(songCount = 10_000)
        val small = LocalPlaylistSyncMutation(expectedPrimaryDigest = "b".repeat(64), restoredPlaylistIds = listOf(3L))
        val outbox = LocalPlaylistSyncMutationOutbox(listOf(removal, small))
        // 比一个 CursorWindow（2 MB）还大，整行读会失败
        assertTrue(Gson().toJson(removal).encodeToByteArray().size > 2 * 1024 * 1024)
        val database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            NeriUserDataDatabase::class.java
        ).build()
        try {
            LocalPlaylistRoomStore(database).writePendingSyncMutationOutbox(outbox)

            val restarted = LocalPlaylistRoomStore(database)
            assertEquals(outbox, restarted.readPendingSyncMutationOutbox())
            restarted.clearPendingSyncMutationOutbox()
            assertNull(restarted.readPendingSyncMutationOutbox())
        } finally {
            database.close()
        }
    }

    private fun removalOf(songCount: Int): LocalPlaylistSyncMutation {
        val deviceId = "3f0c6a52-7d1e-4b8f-9a63-5c2e8d417b90"
        return LocalPlaylistSyncMutation(
            expectedPrimaryDigest = "a".repeat(64),
            addedSongDeletions = List(songCount) { index ->
                SyncPlaylistSongDeletion(
                    playlistId = 1_700_000_000_000L,
                    songId = 1_800_000_000L + index,
                    album = "网易云音乐第 $index 张专辑",
                    deletedAt = 1_790_000_000_000L,
                    deviceId = deviceId,
                    removedMembershipTokens = listOf(SyncCausalToken(deviceId, index + 1L))
                )
            }
        )
    }
}
