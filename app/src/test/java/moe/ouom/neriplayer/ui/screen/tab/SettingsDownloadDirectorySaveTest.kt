package moe.ouom.neriplayer.ui.screen.tab

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.core.net.toUri
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.AndroidDownloadDirectoryApplyGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.DownloadDirectoryApplyGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.DownloadDirectoryApplyOwner
import moe.ouom.neriplayer.ui.settings.owner.AppSettingsCacheClearOwner
import moe.ouom.neriplayer.ui.settings.route.AppStorageSettingsActions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 新目录没有真正存下来之前，旧目录的权限不能放掉：重启后用的还是旧目录 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SettingsDownloadDirectorySaveTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val saving = CopyOnWriteArrayList<String?>()
    private val page = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
    private val manager = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val repository by lazy { spy(SettingsRepository(context)) }

    @Before
    fun setUp() = runBlocking {
        endFolderChange()
        SettingsRepository(context).setDownloadDirectory(OLD_FOLDER, "Old")
        ManagedDownloadStorage.updateConfiguredTreeUri(OLD_FOLDER)
        hold(OLD_FOLDER)
    }

    @After
    fun tearDown() = runBlocking {
        page.cancel()
        manager.cancel()
        ManagedDownloadStorage.updateConfiguredTreeUri(null)
        SettingsRepository(context).setDownloadDirectory(null, null)
        endFolderChange()
    }

    @Test
    fun `the old folder stays in use when the new one cannot be saved`() = runBlocking {
        doAnswer { throw IOException("no space left") }.`when`(repository).setDownloadDirectory(NEW_FOLDER, "New")

        val failure = runCatching { owner().apply(NEW_FOLDER, "New", OLD_FOLDER, true) }.exceptionOrNull()

        assertEquals(OLD_FOLDER, savedFolder())
        assertTrue("the old folder is still allowed", holds(OLD_FOLDER))
        assertTrue("the old folder is still in use", ManagedDownloadStorage.isConfiguredDirectoryUri(OLD_FOLDER))
        assertEquals("no space left", assertNotNullFailure(failure).message)
        assertEquals(ManagedLibraryProcessingState.Idle, ManagedLibraryProcessingCoordinator.state.value)
    }

    @Test
    fun `leaving the page while the folder is being saved does not lose it`() = runBlocking {
        val leavePage = CompletableDeferred<Unit>()
        doAnswer { call ->
            saving += call.getArgument<String?>(0)
            // 离开页面和存设置同时发生
            leavePage.complete(Unit)
            Thread.sleep(SETTLE_MS)
            call.callRealMethod()
        }.`when`(repository).setDownloadDirectory(NEW_FOLDER, "New")

        val change = page.launch { owner().apply(NEW_FOLDER, "New", OLD_FOLDER, true) }
        withTimeout(WAIT_LIMIT_MS) {
            leavePage.await()
            page.cancel()
            change.join()
            manager.coroutineContext.job.children.forEach { it.join() }
        }

        assertEquals(listOf<String?>(NEW_FOLDER), saving)
        assertEquals(holds(OLD_FOLDER), savedFolder() == OLD_FOLDER)
    }

    private fun assertNotNullFailure(failure: Throwable?): Throwable {
        assertNotNull("the page is told that the folder was not changed", failure)
        return checkNotNull(failure)
    }

    private fun owner(): DownloadDirectoryApplyOwner {
        val actions = AppStorageSettingsActions(
            repository, page, mock(AppSettingsCacheClearOwner::class.java), SnackbarHostState()
        )
        val gateway = object : DownloadDirectoryApplyGateway by AndroidDownloadDirectoryApplyGateway(context) {
            // 扫描归下载管理器，离开设置页也会跑完
            override fun refresh(
                operationId: String,
                onResult: suspend (ManagedLibraryRefreshOutcome) -> Unit
            ): Deferred<Unit> = manager.async { onResult(ManagedLibraryRefreshOutcome.Published("folder", 1)) }
        }
        return DownloadDirectoryApplyOwner(
            gateway = gateway,
            resources = context.resources,
            onDirectoryUriChange = { uri, label -> actions.onDownloadDirectoryUriChange(uri, label) },
            onInlineMessageChange = {},
            isPreparingState = mutableStateOf(false),
            permissionLostState = mutableStateOf(false)
        )
    }

    private suspend fun savedFolder(): String? = SettingsRepository(context).downloadDirectoryUriFlow.first()

    private fun hold(folder: String) = context.contentResolver.takePersistableUriPermission(
        folder.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    )

    private fun holds(folder: String): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == folder.toUri() }

    private suspend fun endFolderChange() {
        ManagedLibraryProcessingCoordinator.restore(context).operationId?.let { operationId ->
            ManagedLibraryProcessingCoordinator.complete(context, operationId)
        }
    }

    private companion object {
        const val OLD_FOLDER = "content://com.android.externalstorage.documents/tree/primary%3AOld"
        const val NEW_FOLDER = "content://com.android.externalstorage.documents/tree/primary%3ANew"
        const val SETTLE_MS = 300L
        const val WAIT_LIMIT_MS = 20_000L
    }
}
