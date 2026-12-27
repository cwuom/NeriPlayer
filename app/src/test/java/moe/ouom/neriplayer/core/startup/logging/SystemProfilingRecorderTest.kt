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
import org.mockito.Mockito.times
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
        val anr = ProfilingTrigger.TRIGGER_TYPE_ANR
        assertEquals(listOf(anr), SystemProfilingRecorder.triggerTypes(ALL, 36))
        assertEquals(listOf(anr, ProfilingTrigger.TRIGGER_TYPE_OOM), SystemProfilingRecorder.triggerTypes(ALL, 37))
        assertEquals(listOf(anr), SystemProfilingRecorder.triggerTypes(setOf(Kind.HangTrace), 37))
    }

    @Test
    fun `memory snapshots need debug mode, always recording logs is not enough`() {
        assertEquals(emptySet<Kind>(), SystemProfilingRecorder.wantedKinds(recordingLogs = false, devMode = true))
        assertEquals(setOf(Kind.HangTrace), SystemProfilingRecorder.wantedKinds(recordingLogs = true, devMode = false))
        assertEquals(ALL, SystemProfilingRecorder.wantedKinds(recordingLogs = true, devMode = true))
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
            recorder.record(ALL)
            recorder.record(emptySet())
        }
        assertEquals(0, SystemRecordFiles.clear(SystemRecordFiles.directory(app)))
    }

    @Test
    fun `results are kept while recording and thrown away after it was turned off`() {
        val (app, manager) = appWithProfiling()
        val recorder = SystemProfilingRecorder(app)
        recorder.record(ALL)
        val listener = checkNotNull(listener)
        verify(manager).addProfilingTriggers(anyList())

        listener.accept(result("first"))
        listener.accept(failedResult())
        recorder.record(emptySet())
        val late = result("late")
        listener.accept(late)

        // 没有监听时系统会丢下已经写好的文件，所以关掉后也不能撤
        verify(manager, never()).unregisterForAllProfilingResults(any())
        assertEquals(listOf("first"), kept(app))
        assertFalse(File(checkNotNull(late.resultFilePath)).exists())
    }

    @Test
    fun `leaving debug mode stops memory snapshots but not hang traces`() {
        val (app, manager) = appWithProfiling()
        val recorder = SystemProfilingRecorder(app)
        recorder.record(ALL)
        recorder.record(setOf(Kind.HangTrace))
        val listener = checkNotNull(listener)
        listener.accept(result("heap", ProfilingTrigger.TRIGGER_TYPE_OOM))
        listener.accept(result("trace"))

        assertEquals(listOf("trace"), kept(app))
        verify(manager).registerForAllProfilingResults(any(), any())
        verify(manager, times(2)).clearProfilingTriggers()
    }

    @Test
    fun `a refused withdrawal is tried again and results are thrown away meanwhile`() {
        val (app, manager) = appWithProfiling()
        val recorder = SystemProfilingRecorder(app)
        recorder.record(ALL)
        doThrow(IllegalStateException("binder")).doNothing().`when`(manager).clearProfilingTriggers()

        recorder.record(emptySet())
        checkNotNull(listener).accept(result("meanwhile"))
        repeat(2) { recorder.record(emptySet()) }

        verify(manager, times(3)).clearProfilingTriggers()
        assertEquals(emptyList<String>(), kept(app))
    }

    @Test
    fun `nothing is requested until the results have a receiver`() {
        val (app, manager) = appWithProfiling()
        doThrow(IllegalStateException("binder")).doNothing().`when`(manager).registerForAllProfilingResults(any(), any())
        val recorder = SystemProfilingRecorder(app)

        recorder.record(ALL)
        verify(manager, never()).addProfilingTriggers(anyList())
        repeat(2) { recorder.record(ALL) }

        verify(manager, times(2)).registerForAllProfilingResults(any(), any())
        verify(manager).addProfilingTriggers(anyList())
    }

    @Test
    fun `requests left over from an earlier start are withdrawn while logging is off`() {
        val (app, manager) = appWithProfiling()
        val recorder = SystemProfilingRecorder(app)
        repeat(2) { recorder.record(emptySet()) }
        val left = result("left over")
        checkNotNull(listener).accept(left)

        verify(manager).clearProfilingTriggers()
        verify(manager, never()).addProfilingTriggers(anyList())
        assertFalse(File(checkNotNull(left.resultFilePath)).exists())
    }

    private fun kept(app: Application) = SystemRecordFiles.list(SystemRecordFiles.directory(app)).map { it.readText() }

    private fun appWithProfiling(): Pair<Application, ProfilingManager> {
        val manager = mock(ProfilingManager::class.java)
        doAnswer { listener = it.getArgument(1); null }.`when`(manager).registerForAllProfilingResults(any(), any())
        val app = mock(Application::class.java)
        `when`(app.getSystemService(ProfilingManager::class.java)).thenReturn(manager)
        `when`(app.filesDir).thenReturn(temporaryFolder.root)
        return app to manager
    }

    private fun result(content: String, trigger: Int = ProfilingTrigger.TRIGGER_TYPE_ANR): ProfilingResult = failedResult(trigger).also {
        val file = temporaryFolder.newFile("$content.perfetto-trace").apply { writeText(content) }
        `when`(it.resultFilePath).thenReturn(file.path)
    }

    private fun failedResult(trigger: Int = ProfilingTrigger.TRIGGER_TYPE_ANR): ProfilingResult =
        mock(ProfilingResult::class.java).also { `when`(it.triggerType).thenReturn(trigger) }

    private companion object {
        val ALL = setOf(Kind.HangTrace, Kind.MemorySnapshot)
    }
}
