package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.request.clearPendingDownloadQueue
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.listPendingQueuedDownloads
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.upsertPendingDownloadQueue
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PendingDownloadQueueClearDelegationTest {
    @Test
    fun `null keys clear the stored pending queue`() {
        assertQueueAfterClear(keysToClear = { null }, remainingKeys = { emptyList() })
    }

    @Test
    fun `empty keys preserve the stored pending queue`() {
        assertQueueAfterClear(keysToClear = { emptySet() }, remainingKeys = { it })
    }

    @Test
    fun `selected keys remove only matching stored pending entries`() {
        assertQueueAfterClear(keysToClear = { setOf(it[0], it[2]) }, remainingKeys = { listOf(it[1]) })
    }

    private fun assertQueueAfterClear(
        keysToClear: (List<String>) -> Set<String>?,
        remainingKeys: (List<String>) -> List<String>
    ) {
        val fixture = DownloadExecutionRoomFixture()
        val previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        try {
            val context = fixture.context
            val songs = (101L..103L).map { testSong(it) }
            val keys = songs.map { it.stableKey() }
            upsertPendingDownloadQueue(context, songs)
            assertEquals(keys, listPendingQueuedDownloads(context).map { it.stableKey })

            clearPendingDownloadQueue(context, keysToClear(keys))

            assertEquals(remainingKeys(keys), listPendingQueuedDownloads(context).map { it.stableKey })
        } finally {
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }
}
