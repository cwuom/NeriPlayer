package moe.ouom.neriplayer.ui.screen.tab

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.MigrationStage
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.DownloadDirectoryDialogs
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.DownloadDirectorySettingsController
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.PendingDownloadDirectoryChange
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 换下载目录时弹出的几个窗口：该出现的时候出现，按钮做它写着的事 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsDownloadDirectoryDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val resources = ApplicationProvider.getApplicationContext<Application>().resources
    private val answers = mutableListOf<Pair<String, PendingDownloadDirectoryChange?>>()
    private val pendingChange = mutableStateOf<PendingDownloadDirectoryChange?>(null)
    private val preparing = mutableStateOf(false)
    private val liveProgress = mutableStateOf<MigrationProgress?>(null)
    private val savedProgress = mutableStateOf<MigrationProgress?>(null)
    private val processing = mutableStateOf<ManagedLibraryProcessingState>(ManagedLibraryProcessingState.Idle)

    private val filledFolder = PendingDownloadDirectoryChange(
        previousUri = null,
        targetUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
        targetSummary = "Music",
        releaseTargetPermissionOnCancel = true,
        targetNonEmpty = true
    )

    @Before
    fun showSettingsDialogs() {
        val controller = DownloadDirectorySettingsController(
            currentSummaryState = mutableStateOf("Default"),
            permissionLostState = mutableStateOf(false),
            hasActiveDownloadOperationsState = mutableStateOf(false),
            showSwitchWarningState = mutableStateOf(false),
            pendingChangeState = pendingChange,
            isPreparingState = preparing,
            isMigratingState = mutableStateOf(false),
            migrationProgressState = liveProgress,
            persistedMigrationProgressState = savedProgress,
            libraryProcessingState = processing,
            onPickRequested = {},
            onResetRequested = {},
            onCancelPreparation = { answers += "stop checking" to null },
            onDismissSwitchWarning = {},
            onConfirmSwitchWarning = {},
            onCancelPendingChange = { answers += "cancel" to it },
            onSkipPendingChange = { answers += "keep old files" to it },
            onConfirmPendingChange = { answers += "move files" to it }
        )
        composeRule.setContent { MaterialTheme { DownloadDirectoryDialogs(controller) } }
    }

    @Test
    fun `a slow folder check can be cancelled`() {
        preparing.value = true

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_download_directory_preparing_desc))
            .assertIsDisplayed()
        click(CoreCommonR.string.action_cancel)

        composeRule.runOnIdle { assertEquals(listOf("stop checking" to null), answers) }
    }

    @Test
    fun `each answer about the old files does what its button says`() {
        pendingChange.value = filledFolder

        click(CoreCommonR.string.settings_download_directory_migrate_cancel)
        click(CoreCommonR.string.settings_download_directory_migrate_skip)
        click(CoreCommonR.string.settings_download_directory_migrate_confirm)

        composeRule.runOnIdle {
            assertEquals(listOf("cancel", "keep old files", "move files").map { it to filledFolder }, answers)
        }
    }

    @Test
    fun `only a chosen folder that already has files warns about them`() {
        pendingChange.value = filledFolder
        composeRule.onNodeWithText(conflictWarning).assertIsDisplayed()

        pendingChange.value = filledFolder.copy(targetNonEmpty = false)
        composeRule.onNodeWithText(conflictWarning).assertDoesNotExist()

        // 换回应用自己的目录，里面本来就是自己的文件
        pendingChange.value = filledFolder.copy(targetUri = null)
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_download_directory_migrate_confirm))
            .assertIsDisplayed()
        composeRule.onNodeWithText(conflictWarning).assertDoesNotExist()
    }

    @Test
    fun `a move picked up again after a restart shows how far it was`() {
        savedProgress.value = copying(2, "Saved song.flac")

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_download_directory_migrating_stage_copying))
            .assertIsDisplayed()
        composeRule.onNodeWithText(movedFiles(2)).assertIsDisplayed()
        composeRule.onNodeWithText(currentFile("Saved song.flac")).assertIsDisplayed()

        liveProgress.value = copying(3, "Next song.flac")

        composeRule.onNodeWithText(movedFiles(3)).assertIsDisplayed()
        composeRule.onNodeWithText(currentFile("Next song.flac")).assertIsDisplayed()
    }

    @Test
    fun `the dialogs step aside while the notice above the page shows the same work`() {
        savedProgress.value = copying(2, "Saved song.flac")
        composeRule.onNodeWithText(movedFiles(2)).assertIsDisplayed()

        processing.value = ManagedLibraryProcessingState.Running(
            operationId = "directory-change",
            reason = ManagedLibraryProcessingReason.DIRECTORY_CHANGE,
            phase = ManagedLibraryProcessingPhase.REBUILDING_INDEX
        )

        composeRule.onNodeWithText(movedFiles(2)).assertDoesNotExist()
    }

    private val conflictWarning = text(CoreCommonR.string.settings_download_directory_migrate_conflict_warning)

    private fun click(label: Int) {
        composeRule.onNodeWithText(text(label)).assertIsDisplayed().performClick()
    }

    private fun text(id: Int): String = resources.getString(id)

    private fun currentFile(name: String): String =
        resources.getString(CoreCommonR.string.settings_download_directory_migrating_current, name)

    private fun movedFiles(count: Int): String = resources.getQuantityString(
        AppR.plurals.settings_download_directory_migrating_progress_files, 4, count, 4
    )

    private fun copying(files: Int, currentFileName: String) = MigrationProgress(
        stage = MigrationStage.COPYING,
        totalFiles = 4,
        processedFiles = files,
        copiedFiles = files,
        copiedBytes = files * 10L,
        totalBytes = 40,
        metadataFilesProcessed = 0,
        metadataFilesTotal = 4,
        cleanupFilesProcessed = 0,
        cleanupFilesTotal = 4,
        currentFileName = currentFileName
    )
}
