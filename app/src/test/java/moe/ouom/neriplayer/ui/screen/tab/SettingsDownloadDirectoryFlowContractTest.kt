package moe.ouom.neriplayer.ui.screen.tab

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.PendingDownloadDirectoryChange
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.isDownloadDirectoryChangeEnabled
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.DirectoryChangeBlockReason
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.directoryChangeBlockReason
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.shouldReleaseBlockedDirectoryGrant
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.resolveDownloadDirectoryProcessingPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.download.migration.shouldAttemptMigrationAutoResume
import moe.ouom.neriplayer.ui.screen.tab.settings.download.migration.shouldRetryMigrationSnapshotRead
import moe.ouom.neriplayer.ui.screen.tab.settings.download.migration.shouldStopMigrationRecoveryAfterNoProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.MigrationStage

class SettingsDownloadDirectoryFlowContractTest {
    @Test
    fun `migration snapshot recovery has bounded reads and one auto resume attempt`() {
        assertTrue(shouldRetryMigrationSnapshotRead(consecutiveFailures = 0))
        assertTrue(shouldRetryMigrationSnapshotRead(consecutiveFailures = 2))
        assertFalse(shouldRetryMigrationSnapshotRead(consecutiveFailures = 3))

        assertTrue(
            shouldAttemptMigrationAutoResume(
                shouldResume = true,
                autoResumeAttempted = false
            )
        )
        assertFalse(
            shouldAttemptMigrationAutoResume(
                shouldResume = true,
                autoResumeAttempted = true
            )
        )
        assertFalse(
            shouldAttemptMigrationAutoResume(
                shouldResume = false,
                autoResumeAttempted = false
            )
        )

        assertTrue(
            shouldStopMigrationRecoveryAfterNoProgress(
                shouldPreserveUi = true,
                needsRecovery = true,
                snapshotChanged = false,
                autoResumeAttempted = true
            )
        )
        assertFalse(
            shouldStopMigrationRecoveryAfterNoProgress(
                shouldPreserveUi = true,
                needsRecovery = true,
                snapshotChanged = true,
                autoResumeAttempted = true
            )
        )
        assertFalse(
            shouldStopMigrationRecoveryAfterNoProgress(
                shouldPreserveUi = true,
                needsRecovery = true,
                snapshotChanged = false,
                autoResumeAttempted = false
            )
        )
    }

    @Test
    fun `pending change releases only a distinct previous grant and warns for a populated custom target`() {
        val previous = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FNeriPlayer"
        val equivalent = previous + "/document/primary%3AMusic%2FNeriPlayer"
        val different = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FNeriPlayer"
        val pending = PendingDownloadDirectoryChange(previous, different, "Downloads", true, true)

        assertTrue(pending.shouldReleasePreviousPermission)
        assertTrue(pending.shouldShowTargetConflictWarning)
        assertFalse(pending.copy(targetUri = equivalent).shouldReleasePreviousPermission)
        assertFalse(pending.copy(targetUri = null).shouldShowTargetConflictWarning)
        assertFalse(pending.copy(previousUri = null).shouldReleasePreviousPermission)
        assertFalse(pending.copy(targetNonEmpty = false).shouldShowTargetConflictWarning)
    }

    @Test
    fun `generic retry copy does not claim the readable directory is unavailable`() {
        val localizedResources = listOf(
            "modules/common/src/main/res/values/strings_settings_general.xml",
            "modules/common/src/main/res/values-zh/strings_settings_general.xml"
        ).map { path -> sourceFamilyFile(path).readText() }

        localizedResources.forEach { resources ->
            val retryCopy = resources
                .substringAfter("<string name=\"managed_library_processing_retry\">")
                .substringBefore("</string>")
            assertFalse(retryCopy.contains("无法读取"))
            assertFalse(retryCopy.contains("temporarily unavailable", ignoreCase = true))
            assertTrue(
                retryCopy.contains("自动重试") ||
                    retryCopy.contains("Retrying in the background", ignoreCase = true)
            )
        }
    }

    @Test
    fun `shared processing state suppresses duplicate local dialogs`() {
        val state = ManagedLibraryProcessingState.Running(
            operationId = "operation",
            reason = ManagedLibraryProcessingReason.DIRECTORY_CHANGE,
            phase = ManagedLibraryProcessingPhase.REBUILDING_INDEX
        )

        val presentation = resolveDownloadDirectoryProcessingPresentation(
            isPreparing = true,
            isMigrating = true,
            processingState = state,
            migrationProgress = null
        )

        assertFalse(presentation.showPreparation)
        assertFalse(presentation.showMigration)
        assertTrue(presentation.usesSharedProcessing)
    }

    @Test
    fun `directory actions are enabled only while all storage owners are idle`() {
        val idle = ManagedLibraryProcessingState.Idle
        val busy = ManagedLibraryProcessingState.Running(
            operationId = "storage",
            reason = ManagedLibraryProcessingReason.DIRECTORY_CHANGE,
            phase = ManagedLibraryProcessingPhase.REBUILDING_INDEX
        )

        assertTrue(isDownloadDirectoryChangeEnabled(false, false, false, idle))
        assertFalse(isDownloadDirectoryChangeEnabled(true, false, false, idle))
        assertFalse(isDownloadDirectoryChangeEnabled(false, true, false, idle))
        assertFalse(isDownloadDirectoryChangeEnabled(false, false, true, idle))
        assertFalse(isDownloadDirectoryChangeEnabled(false, false, false, busy))
    }

    @Test
    fun `directory guard prioritizes shared processing then preparation before downloads`() {
        val busy = ManagedLibraryProcessingState.Running(
            operationId = "storage",
            reason = ManagedLibraryProcessingReason.DIRECTORY_CHANGE,
            phase = ManagedLibraryProcessingPhase.REBUILDING_INDEX
        )
        var downloadChecks = 0
        val activeDownloads = { downloadChecks++; true }

        assertEquals(
            DirectoryChangeBlockReason.LIBRARY_PROCESSING,
            directoryChangeBlockReason(false, false, false, busy, activeDownloads)
        )
        assertEquals(
            DirectoryChangeBlockReason.PREPARATION_OR_MIGRATION,
            directoryChangeBlockReason(
                true,
                false,
                false,
                ManagedLibraryProcessingState.Idle,
                activeDownloads
            )
        )
        assertEquals(
            DirectoryChangeBlockReason.PREPARATION_OR_MIGRATION,
            directoryChangeBlockReason(
                false,
                false,
                true,
                ManagedLibraryProcessingState.Idle,
                activeDownloads
            )
        )
        assertEquals(0, downloadChecks)
        assertEquals(
            DirectoryChangeBlockReason.ACTIVE_DOWNLOADS,
            directoryChangeBlockReason(
                true,
                true,
                false,
                ManagedLibraryProcessingState.Idle,
                activeDownloads
            )
        )
        assertEquals(
            DirectoryChangeBlockReason.NONE,
            directoryChangeBlockReason(
                false,
                false,
                false,
                ManagedLibraryProcessingState.Idle
            ) { false }
        )
    }

    @Test
    fun `blocked picker releases only a newly acquired distinct permission`() {
        val previous = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FNeriPlayer"
        val equivalent = previous + "/document/primary%3AMusic%2FNeriPlayer"
        val different = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FNeriPlayer"

        assertTrue(shouldReleaseBlockedDirectoryGrant(previous, different, true))
        assertFalse(shouldReleaseBlockedDirectoryGrant(previous, equivalent, true))
        assertFalse(shouldReleaseBlockedDirectoryGrant(previous, null, true))
        assertFalse(shouldReleaseBlockedDirectoryGrant(previous, different, false))
    }

    @Test
    fun `local migration dialog is visible only before shared worker starts`() {
        val presentation = resolveDownloadDirectoryProcessingPresentation(
            isPreparing = false,
            isMigrating = true,
            processingState = ManagedLibraryProcessingState.Idle,
            migrationProgress = null
        )

        assertFalse(presentation.showPreparation)
        assertTrue(presentation.showMigration)
        assertFalse(presentation.usesSharedProcessing)
    }

    @Test
    fun `preparation dialog remains available while probes are running`() {
        val presentation = resolveDownloadDirectoryProcessingPresentation(
            isPreparing = true,
            isMigrating = false,
            processingState = ManagedLibraryProcessingState.Idle,
            migrationProgress = null
        )

        assertTrue(presentation.showPreparation)
        assertFalse(presentation.showMigration)
    }

    @Test
    fun `durable migration progress suppresses preparation before shared processing starts`() {
        val progress = MigrationProgress(
            stage = MigrationStage.COPYING,
            totalFiles = 1,
            processedFiles = 0,
            copiedFiles = 0,
            copiedBytes = 0,
            totalBytes = 0,
            metadataFilesProcessed = 0,
            metadataFilesTotal = 1,
            cleanupFilesProcessed = 0,
            cleanupFilesTotal = 1
        )
        val presentation = resolveDownloadDirectoryProcessingPresentation(
            isPreparing = true,
            isMigrating = false,
            processingState = ManagedLibraryProcessingState.Idle,
            migrationProgress = progress
        )

        assertFalse(presentation.showPreparation)
        assertTrue(presentation.showMigration)
    }

    @Test
    fun `idle and persisted migration progress select distinct dialog states`() {
        val idle = resolveDownloadDirectoryProcessingPresentation(
            isPreparing = false,
            isMigrating = false,
            processingState = ManagedLibraryProcessingState.Idle,
            migrationProgress = null
        )
        assertFalse(idle.showPreparation)
        assertFalse(idle.showMigration)

        val progress = resolveDownloadDirectoryProcessingPresentation(
            isPreparing = false,
            isMigrating = false,
            processingState = ManagedLibraryProcessingState.Idle,
            migrationProgress = MigrationProgress(
                stage = MigrationStage.COPYING,
                totalFiles = 1,
                processedFiles = 0,
                copiedFiles = 0,
                copiedBytes = 0,
                totalBytes = 0,
                metadataFilesProcessed = 0,
                metadataFilesTotal = 1,
                cleanupFilesProcessed = 0,
                cleanupFilesTotal = 1
            )
        )
        assertFalse(progress.showPreparation)
        assertTrue(progress.showMigration)
    }
}
