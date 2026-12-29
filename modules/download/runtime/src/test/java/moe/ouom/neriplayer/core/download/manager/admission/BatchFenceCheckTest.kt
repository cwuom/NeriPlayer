package moe.ouom.neriplayer.core.download.manager.admission

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearOwnership
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class BatchFenceCheckTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val harness = DownloadClearTestHarness(directory)
    private val admission get() = harness.manager.admission

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `tapping download on a long playlist does not check a file once per song`() {
        val fileChecks = AtomicInteger()
        val context = object : ContextWrapper(harness.context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = super.getFilesDir().also { fileChecks.incrementAndGet() }
        }
        val songs = (1..500).map { "song-$it" }

        val ticket = admission.openDownloadAdmissionTicketForStableKeysOrNull(context, songs)

        assertNotNull(ticket)
        assertTrue(admission.isDownloadAdmissionTicketCurrentForStableKeys(context, ticket!!, songs))
        assertTrue("${fileChecks.get()} file checks for two questions about 500 songs", fileChecks.get() <= 4)
    }

    @Test
    fun `a cancelled song still holds back the batch it is part of, and no other`() {
        val ticket = admission.openDownloadAdmissionTicketForStableKeysOrNull(harness.context, listOf("cancelled"))!!
        val fence = PersistentDownloadClearFenceStore
        fence.beginClear(DownloadClearPurpose.TASK_PROGRESS)
        assertTrue(fence.activate(harness.context, DownloadClearOwnership(operationIds = emptySet(), stableKeys = setOf("cancelled"))))

        assertNull(admission.openDownloadAdmissionTicketForStableKeysOrNull(harness.context, listOf("other", "cancelled")))
        assertFalse(admission.isDownloadAdmissionTicketCurrentForStableKeys(harness.context, ticket, listOf("cancelled")))
        assertEquals(ticket, admission.openDownloadAdmissionTicketForStableKeysOrNull(harness.context, listOf("other")))
    }
}
