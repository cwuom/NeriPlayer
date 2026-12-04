package moe.ouom.neriplayer.core.download

import android.content.Context
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.admission.GlobalDownloadManagerAdmissionPort
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.GlobalDownloadManagerCancellationRecoveryPort
import moe.ouom.neriplayer.core.download.manager.batch.network.GlobalDownloadManagerNetworkPolicyPausePort
import moe.ouom.neriplayer.core.download.manager.batch.presentation.GlobalDownloadManagerBatchPresentationPort
import moe.ouom.neriplayer.core.download.manager.batch.request.GlobalDownloadManagerBatchRequestsPort
import moe.ouom.neriplayer.core.download.manager.catalog.GlobalDownloadManagerCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.recovery.GlobalDownloadManagerLegacyPreviewClipsPort
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerRuntimePort
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerSchedulingPort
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
    fun `admission adapter resolves the persisted member key`() {
        val key = GlobalDownloadManagerAdmissionPort.resolveBatchWaitingOperationStableKey(
            directRequest = null,
            metadataStableKey = "  ",
            identityStableKey = "  song-key  "
        )

        assertEquals("song-key", key)
        assertFalse(GlobalDownloadManagerAdmissionPort.isBatchWaitingOperationReadable(null, false, key, key))
    }

    @Test
    fun `presentation adapter uses the stored song identity`() {
        val port = GlobalDownloadManagerBatchPresentationPort

        assertTrue(port.isMetadataOwnedBySong(DownloadedAudioMetadata(stableKey = song.stableKey()), song))
        assertFalse(port.isMetadataOwnedBySong(DownloadedAudioMetadata(stableKey = "another-song"), song))
    }

    @Test
    fun `batch request adapter accepts a direct hit without an operation`() = runTest {
        val settled = GlobalDownloadManagerBatchRequestsPort.settleAlreadyDownloadedOperation(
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
    fun `runtime adapter preserves the preferred local playback path`() {
        val localSong = song.copy(localFilePath = "/music/Song.mp3", mediaUri = "https://example.invalid/song")

        assertEquals("/music/Song.mp3", GlobalDownloadManagerRuntimePort.resolveSongLocation(localSong))
        assertNull(GlobalDownloadManagerRuntimePort.resolveSongLocation(localSong.copy(localFilePath = null)))
    }

    @Test
    fun `scheduling adapter declines wifi recovery without a network service`() {
        `when`(context.applicationContext).thenReturn(context)

        assertFalse(GlobalDownloadManagerSchedulingPort.onWifiBoundDownloadNetworkRestored(context, "port_test"))
    }

    @Test
    fun `legacy preview adapter rejects a directory before probing audio`() = runTest {
        val directory = StoredEntry("music", "/music", "", "/music", 0L, 0L, isDirectory = true)
        val probe = GlobalDownloadManagerLegacyPreviewClipsPort.inspectFinalizedDownloadedAudio(context, directory)

        assertFalse(probe.readable)
        assertNull(probe.durationMs)
    }

    @Test
    fun `network pause adapter skips wake scheduling when there are no affected songs`() {
        GlobalDownloadManagerNetworkPolicyPausePort.scheduleWifiBoundDownloadWakeTasks(context, emptySet())

        verifyNoInteractions(context)
    }
}
