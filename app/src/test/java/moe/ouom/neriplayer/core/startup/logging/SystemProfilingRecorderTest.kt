package moe.ouom.neriplayer.core.startup.logging

import android.app.Application
import android.os.ProfilingManager
import android.os.ProfilingResult
import android.os.ProfilingTrigger
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.function.Consumer
import moe.ouom.neriplayer.util.crash.SystemRecordFiles
import moe.ouom.neriplayer.util.crash.SystemRecordFiles.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SystemProfilingRecorderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private var listener: Consumer<ProfilingResult>? = null

    @Test
    fun `memory snapshots are only requested where the system can take them`() {
        assertEquals(listOf(ProfilingTrigger.TRIGGER_TYPE_ANR), SystemProfilingRecorder.triggerTypes(36))
        assertEquals(
            listOf(ProfilingTrigger.TRIGGER_TYPE_ANR, ProfilingTrigger.TRIGGER_TYPE_OOM), SystemProfilingRecorder.triggerTypes(37)
        )
    }

    @Test
    fun `results of other profiling are left alone`() {
        assertEquals(Kind.HangTrace, SystemProfilingRecorder.recordKind(ProfilingTrigger.TRIGGER_TYPE_ANR))
        assertEquals(Kind.MemorySnapshot, SystemProfilingRecorder.recordKind(ProfilingTrigger.TRIGGER_TYPE_OOM))
        assertNull(SystemProfilingRecorder.recordKind(ProfilingTrigger.TRIGGER_TYPE_APP_FULLY_DRAWN))
    }

    @Test
    fun `a system without the profiling service does not disturb logging`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val recorder = SystemProfilingRecorder(app)
        repeat(2) {
            recorder.setEnabled(true)
            recorder.setEnabled(false)
        }
        assertEquals(0, SystemRecordFiles.clear(SystemRecordFiles.directory(app)))
    }

    @Test
    fun `results are kept while recording and thrown away after it was turned off`() {
        val (app, manager) = appWithProfiling()
        val recorder = SystemProfilingRecorder(app)
        recorder.setEnabled(true)
        val listener = checkNotNull(listener)
        verify(manager).addProfilingTriggers(anyList())
        doThrow(IllegalStateException("binder")).`when`(manager).clearProfilingTriggers()

        listener.accept(result("first"))
        listener.accept(failedResult())
        recorder.setEnabled(false)
        val late = result("late")
        listener.accept(late)

        verify(manager).unregisterForAllProfilingResults(listener)
        assertEquals(listOf("first"), SystemRecordFiles.list(SystemRecordFiles.directory(app)).map { it.readText() })
        assertFalse(File(checkNotNull(late.resultFilePath)).exists())
    }

    @Test
    fun `requests left over from an earlier start are withdrawn while logging is off`() {
        val (app, manager) = appWithProfiling()
        val recorder = SystemProfilingRecorder(app)
        repeat(2) { recorder.setEnabled(false) }

        verify(manager).clearProfilingTriggers()
        verify(manager, never()).addProfilingTriggers(anyList())
    }

    private fun appWithProfiling(): Pair<Application, ProfilingManager> {
        val manager = mock(ProfilingManager::class.java)
        doAnswer { listener = it.getArgument(1); null }.`when`(manager).registerForAllProfilingResults(any(), any())
        val app = mock(Application::class.java)
        `when`(app.getSystemService(ProfilingManager::class.java)).thenReturn(manager)
        `when`(app.filesDir).thenReturn(temporaryFolder.root)
        return app to manager
    }

    private fun result(content: String): ProfilingResult = failedResult().also {
        val file = temporaryFolder.newFile("$content.perfetto-trace").apply { writeText(content) }
        `when`(it.resultFilePath).thenReturn(file.path)
    }

    private fun failedResult(): ProfilingResult = mock(ProfilingResult::class.java).also {
        `when`(it.triggerType).thenReturn(ProfilingTrigger.TRIGGER_TYPE_ANR)
    }
}
