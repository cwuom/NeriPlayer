package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.manager.facade.resolveBatchWaitingOperationStableKeyImpl
import moe.ouom.neriplayer.core.download.manager.facade.isBatchWaitingOperationReadableImpl
import moe.ouom.neriplayer.core.download.manager.runtime.isMetadataOwnedBySong
import android.content.Context
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.GlobalDownloadManagerCancellationRecoveryPort
import moe.ouom.neriplayer.core.download.manager.runtime.scheduleWifiBoundDownloadWakeTasks
import moe.ouom.neriplayer.core.download.manager.runtime.settleAlreadyDownloadedOperation
import moe.ouom.neriplayer.core.download.manager.catalog.GlobalDownloadManagerCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.commit.inspectFinalizedDownloadedAudio
import moe.ouom.neriplayer.core.download.manager.facade.resolveSongLocationImpl
import moe.ouom.neriplayer.core.download.manager.facade.GlobalDownloadManagerInteractionPort
import moe.ouom.neriplayer.core.download.manager.facade.GlobalDownloadManagerRecoveryTriggersPort
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerNetworkPolicyPort
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerSchedulingPort
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerTransferAdmissionPort
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class GlobalDownloadManagerPortsTest {
    private val context = mock(Context::class.java)
    private val song = testSong(1L)

    @Test
    fun `admission rules resolve the persisted member key`() {
        val key = resolveBatchWaitingOperationStableKeyImpl(
            directRequest = null,
            metadataStableKey = "  ",
            identityStableKey = "  song-key  "
        )

        assertEquals("song-key", key)
        assertFalse(isBatchWaitingOperationReadableImpl(null, false, key, key))
    }

    @Test
    fun `presentation identity check uses the stored song identity`() {
        assertTrue(isMetadataOwnedBySong(DownloadedAudioMetadata(stableKey = song.stableKey()), song))
        assertFalse(isMetadataOwnedBySong(DownloadedAudioMetadata(stableKey = "another-song"), song))
    }

    @Test
    fun `batch request settlement accepts a direct hit without an operation`() = runTest {
        val settled = settleAlreadyDownloadedOperation(
            context, song, operationId = null, expectedAttemptId = null, reason = "RECOVERY_ALREADY_PRESENT"
        )

        assertTrue(settled)
        verifyNoInteractions(context)
    }

    @Test
    fun `cancellation adapter leaves an untracked song alone`() {
        val key = "port-test-untracked-song"
        GlobalDownloadManagerCancellationRecoveryPort.scheduleCancellationConvergence(
            context, key, cancellationGeneration = null, operationIds = emptySet()
        )

        assertFalse(GlobalDownloadManager.downloadCancellation.hasConvergence(key))
        verifyNoInteractions(context)
    }

    @Test
    fun `catalog publication adapter proceeds when no deletes are active`() = runTest {
        assertTrue(GlobalDownloadManagerCatalogPublicationPort.awaitAllDownloadedSongDeletions())
    }

    @Test
    fun `local playback resolution preserves the preferred local playback path`() {
        val localSong = song.copy(localFilePath = "/music/Song.mp3", mediaUri = "https://example.invalid/song")

        assertEquals("/music/Song.mp3", resolveSongLocationImpl(localSong))
        assertNull(resolveSongLocationImpl(localSong.copy(localFilePath = null)))
    }

    @Test
    fun `scheduling adapter declines wifi recovery without a network service`() {
        `when`(context.applicationContext).thenReturn(context)

        assertFalse(GlobalDownloadManagerSchedulingPort.onWifiBoundDownloadNetworkRestored(context, "port_test"))
    }

    @Test
    fun `audio probe rejects a directory before probing audio`() = runTest {
        val directory = StoredEntry("music", "/music", "", "/music", 0L, 0L, isDirectory = true)
        val probe = inspectFinalizedDownloadedAudio(context, directory)

        assertFalse(probe.readable)
        assertNull(probe.durationMs)
    }

    @Test
    fun `network wake scheduling skips wake scheduling when there are no affected songs`() {
        scheduleWifiBoundDownloadWakeTasks(context, emptySet())

        verifyNoInteractions(context)
    }
    @Test
    fun `recovery trigger port rejects restoration without a network service`() {
        `when`(context.applicationContext).thenReturn(context)

        assertFalse(GlobalDownloadManagerRecoveryTriggersPort.onWifiBoundDownloadNetworkRestoredImpl(
            context, "port_test", networkGeneration = 0L
        ))
    }

    @Test
    fun `interaction port treats absent admission as an obsolete wake`() = runTest {
        `when`(context.applicationContext).thenReturn(context)

        assertTrue(GlobalDownloadManagerInteractionPort.recoverPendingDownloadsFromWifiWakeImpl(
            context, admissionTicket = null
        ))
    }

    @Test
    fun `network policy port leaves an empty queue alone`() = runTest {
        assertTrue(GlobalDownloadManagerNetworkPolicyPort.deferQueuedDownloadStartForNetworkPolicyIfNeeded(
            context, emptyList(), emptyMap(), 0L, "port_test", deferForNetworkPolicy = false
        ).isEmpty())
    }

    @Test
    fun `transfer admission port leaves an absent claim alone`() = runTest {
        assertNull(GlobalDownloadManagerTransferAdmissionPort.reclaimOrphanedTransferLeaseIfSafe(
            context, song, operationId = null, leaseOwnerId = null, artifactClaim = null, userInitiated = true
        ))
        verifyNoInteractions(context)
    }
}
