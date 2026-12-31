package moe.ouom.neriplayer.core.player.assets

import androidx.work.workDataOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.Failed
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.Installed
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.NotInstalled
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.Unknown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelDownloadTest {
    private val install = MutableStateFlow<KaraokeInstallState>(Unknown)
    private var resumed = 0
    private val shown = mutableListOf<Long>()

    @Test
    fun `a download already running is only followed`() = unconfined {
        install.value = downloading(10)

        val outcome = async { run() }
        install.value = downloading(40)
        assertFalse(outcome.isCompleted)
        install.value = Installed

        assertEquals(ModelDownloadOutcome.DONE, outcome.await())
        assertEquals(listOf(10L, 40L), shown)
        assertEquals(0, resumed)
    }

    @Test
    fun `a download cut off with the app goes on once the files were checked`() = unconfined {
        val outcome = async { run() }
        assertEquals(0, resumed)

        install.value = NotInstalled

        assertEquals(1, resumed)
        assertFalse(outcome.isCompleted)
        install.value = Installed
        assertEquals(ModelDownloadOutcome.DONE, outcome.await())
    }

    @Test
    fun `a model that is already there is not downloaded again`() = unconfined {
        install.value = Installed

        assertEquals(ModelDownloadOutcome.DONE, run())
        assertEquals(0, resumed)
    }

    @Test
    fun `a broken connection is tried again but a full disk is not`() = unconfined {
        install.value = Failed(KaraokeInstallFailure.STORAGE)
        assertEquals(ModelDownloadOutcome.GIVE_UP, run())
        assertEquals(0, resumed)

        install.value = Failed(KaraokeInstallFailure.NETWORK)
        val outcome = async { run() }
        assertEquals(1, resumed)
        install.value = Failed(KaraokeInstallFailure.NETWORK)
        assertEquals(ModelDownloadOutcome.TRY_LATER, outcome.await())
    }

    @Test
    fun `a request survives being stored with the work`() {
        val requests = listOf(
            ModelDownloadRequest(),
            ModelDownloadRequest(accelerator = KaraokeAccelerator.NPU),
            ModelDownloadRequest(accelerator = KaraokeAccelerator.GPU),
            ModelDownloadRequest(thenEnable = true),
            ModelDownloadRequest(unmeteredOnly = true)
        )

        assertEquals(requests, requests.map { it.toData(ModelDownload.VOCAL_SEPARATION).toRequest() })
        // 旧版应用留下的任务
        assertEquals(ModelDownloadRequest(accelerator = KaraokeAccelerator.NPU), workDataOf("npu_only" to true).toRequest())
        assertEquals(ModelDownloadRequest(), workDataOf("npu_only" to false).toRequest())
    }

    @Test
    fun `a download started on wifi does not go on over mobile data`() {
        var onWifi = true
        val work = RecordingDownloadWork()
        val background = BackgroundDownload(ModelDownload.WORD_ALIGNMENT, work) { onWifi }
        background.start(background.newRequest())
        assertTrue(background.permitted)

        onWifi = false
        assertFalse(background.permitted)
        assertTrue(work.started.single().unmeteredOnly)

        // Tapping retry on mobile data is a decision to use it.
        background.start(background.newRequest())
        assertTrue(background.permitted)
        assertFalse(work.started.last().unmeteredOnly)
    }

    @Test
    fun `every model has its own work and notification`() {
        assertEquals(ModelDownload.entries.size, ModelDownload.entries.map { it.workName }.distinct().size)
        assertEquals(ModelDownload.entries.size, ModelDownload.entries.map { it.notificationId }.distinct().size)
    }

    private fun unconfined(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher(), testBody = block)

    private suspend fun run(): ModelDownloadOutcome =
        ModelDownloadTask(install) {
            resumed++
            install.value = downloading(0)
        }.run { shown += it.downloadedBytes }

    private fun downloading(bytes: Long) = KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, bytes, 100)
}
