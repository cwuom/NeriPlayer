package moe.ouom.neriplayer.ui.screen.history.stats.report

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.stats.report.ListeningReportPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningReportExportRestorationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val document = ListeningReportDocument("听歌月报", "report.md", listOf("晴天 * 2"), emptyList())

    @Test
    fun restoredPickerResultWritesThePreparedMarkdown() = runBlocking {
        val output = File.createTempFile("restored-report-", ".md", context.cacheDir)
        try {
            withContext(Dispatchers.Main) {
                val state = SavedStateHandle()
                ListeningReportViewModel(state).launchExport(context, document) { assertEquals(document.filename, it) }
                val restoredState = SavedStateHandle(state.keys().associateWith { state.get<String>(it) })
                val restored = ListeningReportViewModel(restoredState)
                assertTrue(restored.exporting)
                restored.save(context, Uri.fromFile(output)).join()
                assertFalse(restored.exporting)
                assertTrue(restoredState.keys().isEmpty())
            }
            assertEquals(document.markdown(), output.readText())
        } finally {
            output.delete()
        }
    }

    @Test
    fun cancellingThePickerDiscardsTheSnapshot() = runBlocking {
        withContext(Dispatchers.Main) {
            val state = SavedStateHandle()
            val vm = ListeningReportViewModel(state)
            vm.launchExport(context, document) {}
            val snapshot = File(context.cacheDir, checkNotNull(state.get<String>(state.keys().single())))
            assertTrue(snapshot.isFile)
            vm.save(context, null).join()
            assertFalse(snapshot.exists())
            assertFalse(vm.exporting)
            assertTrue(state.keys().isEmpty())
        }
    }

    @Test
    fun missingSnapshotReportsFailureWithoutTruncatingTheDestination() = runBlocking {
        val output = File.createTempFile("existing-report-", ".md", context.cacheDir)
        try {
            output.writeText("original")
            withContext(Dispatchers.Main) {
                val state = SavedStateHandle()
                val vm = ListeningReportViewModel(state)
                vm.open(ListeningReportPeriod(2026, 11).window(java.time.LocalDate.of(2026, 12, 1), java.time.ZoneOffset.UTC))
                vm.launchExport(context, document) {}
                val name = checkNotNull(state.get<String>(state.keys().single()))
                assertTrue(File(context.cacheDir, name).delete())
                vm.save(context, Uri.fromFile(output)).join()
                assertEquals(R.string.report_save_failed, vm.exportMessage)
                vm.close()
            }
            assertEquals("original", output.readText())
        } finally {
            output.delete()
        }
    }
}
