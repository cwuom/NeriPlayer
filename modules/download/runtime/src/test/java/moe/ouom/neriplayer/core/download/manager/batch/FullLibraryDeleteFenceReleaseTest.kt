package moe.ouom.neriplayer.core.download.manager.batch

import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class FullLibraryDeleteFenceReleaseTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val fence = PersistentDownloadClearFenceStore

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `in-process recovery releases a full delete fence whose intent is already cleared`() = runBlocking {
        val context = harness.context
        persistFullLibraryDeleteFence()

        // 进程内的非强制清空请求会复用 FULL 恢复流程，而不是走启动时的强制收敛
        harness.manager.requestAllDownloadTaskCancellation(DownloadClearPurpose.FULL_LIBRARY_DELETE)

        val released = withTimeoutOrNull(RELEASE_TIMEOUT_MS) {
            while (fence.hasPersistedFence(context)) delay(POLL_MS)
            true
        } == true
        assertTrue("finished full delete must not keep blocking downloads", released)
        assertFalse(fence.isActive(context))
        assertFalse(fence.isBlocked(context, stableKey = SONG_KEY))
    }

    @Test
    fun `in-process recovery keeps the full delete fence while the intent is unreadable`() = runBlocking {
        val context = harness.context
        persistFullLibraryDeleteFence()
        File(context.filesDir, INTENT_FILE_NAME).writeText("not json")

        runFullLibraryDeleteRecovery()

        assertTrue(fence.hasPersistedFence(context))
        assertTrue(fence.isBlocked(context, stableKey = SONG_KEY))
    }

    @Test
    fun `full delete recovery leaves a task clear fence to its own recovery`() = runBlocking {
        val context = harness.context
        persistFence(DownloadClearPurpose.TASK_PROGRESS)

        runFullLibraryDeleteRecovery()

        assertTrue(fence.hasPersistedFence(context))
        assertEquals(DownloadClearPurpose.TASK_PROGRESS, fence.activePurpose(context))
    }

    private suspend fun runFullLibraryDeleteRecovery() {
        harness.manager.clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(harness.context)
        withTimeoutOrNull(RELEASE_TIMEOUT_MS) {
            while (harness.manager.downloadClear.isDeferredFullDeleteRecoveryScheduled()) delay(POLL_MS)
        }
        assertFalse(harness.manager.downloadClear.isDeferredFullDeleteRecoveryScheduled())
    }

    private fun persistFullLibraryDeleteFence() {
        persistFence(DownloadClearPurpose.FULL_LIBRARY_DELETE)
        check(fence.isBlocked(harness.context, stableKey = SONG_KEY))
    }

    private fun persistFence(purpose: DownloadClearPurpose) {
        val context = harness.context
        fence.beginClear(purpose)
        check(fence.activate(context))
        check(fence.activePurpose(context) == purpose)
    }

    private companion object {
        const val SONG_KEY = "netease:1"
        const val INTENT_FILE_NAME = "downloaded_song_delete_intent_v1.json"
        const val RELEASE_TIMEOUT_MS = 10_000L
        const val POLL_MS = 25L
    }
}
