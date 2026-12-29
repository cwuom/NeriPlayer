package moe.ouom.neriplayer.core.download.artifact

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.ManagedDownloadArtifactEntity
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 提交音频和标记完成共用同一段查找和租约核对，差别只在租约和完成时间 */
@RunWith(AndroidJUnit4::class)
class ManagedDownloadArtifactCommitTest {
    private val fixture = DownloadExecutionRoomFixture()
    private val context get() = fixture.context
    private val dao get() = fixture.database.managedDownloadArtifactDao()
    private val coordinator = ManagedDownloadArtifactCoordinator()
    private val song = SongItem(1L, "Song", "Artist", "Album", 0L, 0L, null)
    private val audio = StoredEntry("Song.mp3", "/music/Song.mp3", "/music/Song.mp3", null, 42L, 1L)
    private var previousDatabase: NeriUserDataDatabase? = null

    @Before
    fun setUp() {
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
    }

    @After
    fun tearDown() {
        NeriUserDataDatabase.replaceForTest(previousDatabase)
        fixture.close()
    }

    @Test
    fun `committing the audio keeps the lease and finishing gives it back`() = runTest {
        dao.upsert(artifact(rootKey(), "lease").copy(needsReconcile = true, lastErrorCode = "disk"))

        assertEquals(APPLIED, coordinator.markCoreCommitted(context, song, audio, " lease "))
        val committed = row()
        assertEquals("CORE_COMMITTED", committed.state)
        assertEquals("lease", committed.leaseId)
        assertNull(committed.finalizedAtMs)
        assertStored(committed)

        assertEquals(APPLIED, coordinator.markFinalized(context, song, audio, "lease"))
        val finished = row()
        assertEquals("FINALIZED", finished.state)
        assertNull(finished.leaseId)
        assertNotNull(finished.finalizedAtMs)
        assertEquals("the first commit decides the download time", committed.downloadedAtMs, finished.downloadedAtMs)
        assertStored(finished)
    }

    @Test
    fun `a lease that is gone or belongs to another download changes nothing`() = runTest {
        assertEquals(LEASE_LOST, coordinator.markCoreCommitted(context, song, audio, "lease"))
        assertEquals(LEASE_LOST, coordinator.markFinalized(context, song, audio, "lease"))
        assertNull(dao.find(rootKey(), song.stableKey()))

        val other = artifact(rootKey(), "other")
        dao.upsert(other)
        assertEquals(LEASE_LOST, coordinator.markCoreCommitted(context, song, audio, "lease"))
        assertEquals(LEASE_LOST, coordinator.markFinalized(context, song, audio, "lease"))
        assertEquals(other, row())
    }

    @Test
    fun `a download that moved to another directory is found by its lease`() = runTest {
        dao.upsert(artifact("old-root", "lease"))

        assertEquals(APPLIED, coordinator.markCoreCommitted(context, song, audio, "lease"))
        assertEquals("CORE_COMMITTED", dao.find("old-root", song.stableKey())?.state)
        assertEquals(APPLIED, coordinator.markFinalized(context, song, audio, "lease"))
        assertEquals("FINALIZED", dao.find("old-root", song.stableKey())?.state)
        assertNull("no second row in the current directory", dao.find(rootKey(), song.stableKey()))
    }

    @Test
    fun `without a lease a missing record is created`() = runTest {
        assertEquals(APPLIED, coordinator.markFinalized(context, song, audio))
        assertEquals("FINALIZED", row().state)
        assertStored(row())

        assertEquals(APPLIED, coordinator.markCoreCommitted(context, song, audio, rootKeyOverride = " source-root "))
        assertEquals("CORE_COMMITTED", dao.find("source-root", song.stableKey())?.state)
        assertNull(dao.find("source-root", song.stableKey())?.leaseId)
        assertEquals("the current directory is left alone", "FINALIZED", row().state)
    }

    private fun assertStored(row: ManagedDownloadArtifactEntity) {
        assertEquals("/music/Song.mp3", row.audioReference)
        assertEquals("Song.mp3", row.audioName)
        assertEquals(42L, row.fileSize)
        assertFalse(row.needsReconcile)
        assertNull(row.lastErrorCode)
        assertNotNull(row.downloadedAtMs)
    }

    private suspend fun rootKey() = ManagedDownloadStorage.currentSnapshotRootKey(context)

    private suspend fun row() = requireNotNull(dao.find(rootKey(), song.stableKey()))

    private fun artifact(root: String, lease: String) = ManagedDownloadArtifactEntity(
        rootKey = root, stableKey = song.stableKey(), artifactId = "artifact:$root", state = "COMMITTING", leaseId = lease
    )

    private companion object {
        val APPLIED = ManagedDownloadArtifactMutationResult.APPLIED
        val LEASE_LOST = ManagedDownloadArtifactMutationResult.EXPECTED_LEASE_NOT_FOUND
    }
}
