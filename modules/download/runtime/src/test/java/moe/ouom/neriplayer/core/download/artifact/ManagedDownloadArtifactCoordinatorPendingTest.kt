package moe.ouom.neriplayer.core.download.artifact

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot

class ManagedDownloadArtifactCoordinatorPendingTest {
    @Test
    fun `artifact reconciliation keeps pending audio alongside finalized audio`() {
        val finalized = entry(
            name = "final.flac",
            reference = "content://downloads/final"
        )
        val pending = entry(
            name = "pending.flac.npdl_pending.operation.pending",
            reference = "content://downloads/pending"
        )
        val duplicatePending = pending.copy(
            name = "pending-copy.flac.npdl_pending.operation.pending"
        )
        val snapshot = emptyDownloadLibrarySnapshot().copy(
            audioEntries = listOf(finalized),
            pendingAudioEntries = listOf(pending, duplicatePending, pending)
        )

        assertEquals(
            listOf(finalized, pending),
            artifactReconciliationAudioEntries(snapshot)
        )
    }

    @Test
    fun `durable metadata state survives discovery before final promotion`() {
        assertEquals(
            ManagedDownloadArtifactState.CORE_COMMITTED,
            resolveDiscoveredManagedArtifactState(
                finalized = false,
                metadataArtifactState = "CORE_COMMITTED"
            )
        )
        assertEquals(
            ManagedDownloadArtifactState.ASSETS_ENRICHING,
            resolveDiscoveredManagedArtifactState(
                finalized = false,
                metadataArtifactState = "assets_enriching"
            )
        )
        assertEquals(
            ManagedDownloadArtifactState.DEGRADED_COMPLETE,
            resolveDiscoveredManagedArtifactState(
                finalized = false,
                metadataArtifactState = "DEGRADED_COMPLETE"
            )
        )
        assertEquals(
            ManagedDownloadArtifactState.FINALIZED,
            resolveDiscoveredManagedArtifactState(
                finalized = true,
                metadataArtifactState = "CORE_COMMITTED"
            )
        )
        assertEquals(
            ManagedDownloadArtifactState.REPAIR_REQUIRED,
            resolveDiscoveredManagedArtifactState(
                finalized = false,
                metadataArtifactState = "COMMITTING"
            )
        )
    }

    @Test
    fun `catalog does not promote an existing legacy repair state`() {
        assertEquals(
            ManagedDownloadArtifactState.REPAIR_REQUIRED,
            resolveCatalogArtifactState(
                currentState = ManagedDownloadArtifactState.fromPersisted("LEGACY_FALLBACK"),
                hasAudioReference = true
            )
        )
        assertEquals(
            ManagedDownloadArtifactState.FINALIZED,
            resolveCatalogArtifactState(
                currentState = ManagedDownloadArtifactState.FINALIZED,
                hasAudioReference = true
            )
        )
        assertEquals(
            ManagedDownloadArtifactState.FINALIZED,
            resolveCatalogArtifactState(
                currentState = null,
                hasAudioReference = true
            )
        )
    }

    @Test
    fun `batch completion counts only finalized artifacts`() {
        assertTrue(
            isBatchPresentationCompletedArtifactState(
                ManagedDownloadArtifactState.FINALIZED
            )
        )
        listOf(
            ManagedDownloadArtifactState.CORE_COMMITTED,
            ManagedDownloadArtifactState.ASSETS_ENRICHING,
            ManagedDownloadArtifactState.DEGRADED_COMPLETE,
            ManagedDownloadArtifactState.REPAIR_REQUIRED
        ).forEach { state ->
            assertFalse(state.name, isBatchPresentationCompletedArtifactState(state))
        }
    }

    private fun entry(
        name: String,
        reference: String
    ): StoredEntry {
        return StoredEntry(
            name = name,
            reference = reference,
            mediaUri = reference,
            localFilePath = null,
            sizeBytes = 1L,
            lastModifiedMs = 1L
        )
    }
}
