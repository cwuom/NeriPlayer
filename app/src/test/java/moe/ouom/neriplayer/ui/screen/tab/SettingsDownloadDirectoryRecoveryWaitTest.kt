package moe.ouom.neriplayer.ui.screen.tab

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingBusyException
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.AndroidDownloadDirectoryApplyGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.DownloadDirectoryApplyGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.DownloadDirectoryApplyOwner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 残留下载还在往旧目录收尾时，直接换目录要等它结束 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SettingsDownloadDirectoryRecoveryWaitTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val savedFolders = CopyOnWriteArrayList<String?>()
    private lateinit var recovery: AutoCloseable

    private val owner by lazy {
        val gateway = object : DownloadDirectoryApplyGateway by AndroidDownloadDirectoryApplyGateway(context) {
            override fun refresh(
                operationId: String,
                onResult: suspend (ManagedLibraryRefreshOutcome) -> Unit
            ): Deferred<Unit> = CompletableDeferred(Unit)
        }
        DownloadDirectoryApplyOwner(
            gateway = gateway,
            resources = context.resources,
            onDirectoryUriChange = { uri, _ -> savedFolders += uri },
            onInlineMessageChange = {},
            isPreparingState = mutableStateOf(false),
            permissionLostState = mutableStateOf(false)
        )
    }

    @Before
    fun setUp() = runBlocking {
        releaseProcessing()
        ManagedDownloadStorage.updateConfiguredTreeUri(null)
        recovery = checkNotNull(ManagedDownloadDirectoryMutationFence.acquireRecoveryLeaseOrNull(context))
    }

    @After
    fun tearDown() = runBlocking {
        recovery.close()
        ManagedDownloadStorage.updateConfiguredTreeUri(null)
        releaseProcessing()
    }

    @Test
    fun `the folder changes only after a running recovery is done`() = runBlocking {
        val oldFolder = currentFolder()
        val switch = async(Dispatchers.Default) { owner.apply(NEW_FOLDER, "New", null, false) }
        awaitSwitchStarted()
        delay(SETTLE_MS)
        assertEquals(oldFolder, currentFolder())
        assertEquals(emptyList<String?>(), savedFolders)

        recovery.close()
        withTimeout(WAIT_LIMIT_MS) { switch.await() }

        assertNotEquals(oldFolder, currentFolder())
        assertEquals(listOf<String?>(NEW_FOLDER), savedFolders)
    }

    @Test
    fun `a recovery that does not end leaves everything as it was`() = runTest {
        val oldFolder = currentFolder()

        val failure = runCatching { owner.apply(NEW_FOLDER, "New", null, false) }.exceptionOrNull()

        assertTrue(failure.toString(), failure is ManagedLibraryProcessingBusyException)
        assertNothingChanged(oldFolder)
    }

    @Test
    fun `leaving the page while waiting leaves everything as it was`() = runBlocking {
        val oldFolder = currentFolder()
        val switch = launch(Dispatchers.Default) { owner.apply(NEW_FOLDER, "New", null, false) }
        awaitSwitchStarted()
        delay(SETTLE_MS)

        switch.cancelAndJoin()

        assertNothingChanged(oldFolder)
    }

    /** 没换成就不能留下“正在换目录”的记录，否则下载会一直被拦住 */
    private suspend fun assertNothingChanged(oldFolder: String) {
        assertEquals(oldFolder, currentFolder())
        assertEquals(emptyList<String?>(), savedFolders)
        assertEquals(ManagedLibraryProcessingState.Idle, ManagedLibraryProcessingCoordinator.state.value)
        checkNotNull(ManagedDownloadDirectoryMutationFence.acquireRecoveryLeaseOrNull(context)).close()
    }

    private suspend fun awaitSwitchStarted() = withTimeout(WAIT_LIMIT_MS) {
        while (ManagedLibraryProcessingCoordinator.state.value == ManagedLibraryProcessingState.Idle) delay(5L)
    }

    private suspend fun currentFolder(): String = ManagedDownloadStorage.currentSnapshotRootKey(context)

    private suspend fun releaseProcessing() {
        ManagedLibraryProcessingCoordinator.restore(context).operationId?.let { operationId ->
            ManagedLibraryProcessingCoordinator.complete(context, operationId)
        }
    }

    private companion object {
        const val NEW_FOLDER = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        const val SETTLE_MS = 300L
        const val WAIT_LIMIT_MS = 20_000L
    }
}
