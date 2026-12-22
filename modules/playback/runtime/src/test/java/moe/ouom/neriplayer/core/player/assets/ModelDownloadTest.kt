package moe.ouom.neriplayer.core.player.assets

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.Failed
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.Installed
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.NotInstalled
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState.Unknown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelDownloadTest {
    private val install = MutableStateFlow<KaraokeInstallState>(Unknown)
    private var resumed = 0
    private val shown = mutableListOf<Long>()
    private val work = RecordingWork()

    @Test
    fun `a download already running is only followed`() = unconfined {
        install.value = downloading(10)

        val outcome = async { run(restarted = false) }
        install.value = downloading(40)
        assertFalse(outcome.isCompleted)
        install.value = Installed

        assertEquals(ModelDownloadOutcome.DONE, outcome.await())
        assertEquals(listOf(10L, 40L), shown)
        assertEquals(0, resumed)
    }

    @Test
    fun `after the app was killed the download goes on once the files were checked`() = unconfined {
        val outcome = async { run(restarted = true) }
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

        assertEquals(ModelDownloadOutcome.DONE, run(restarted = true))
        assertEquals(0, resumed)
    }

    @Test
    fun `a broken connection is tried again but a full disk is not`() = unconfined {
        install.value = Failed(KaraokeInstallFailure.NETWORK)
        assertEquals(ModelDownloadOutcome.TRY_LATER, run(restarted = false))

        install.value = Failed(KaraokeInstallFailure.STORAGE)
        assertEquals(ModelDownloadOutcome.GIVE_UP, run(restarted = false))
        assertEquals(ModelDownloadOutcome.GIVE_UP, run(restarted = true))
        assertEquals(0, resumed)
    }

    @Test
    fun `work starts with the download and is dropped when the user cancels`() = unconfined {
        backgroundScope.keepDownloading(ModelDownload.WORD_ALIGNMENT, install, work)
        install.value = NotInstalled
        assertEquals(emptyList<String>(), work.calls)

        install.value = downloading(0)
        install.value = downloading(90)
        install.value = NotInstalled

        assertEquals(listOf("start WORD_ALIGNMENT", "cancel WORD_ALIGNMENT"), work.calls)
    }

    @Test
    fun `waiting work survives a broken connection until the switch is turned off`() = unconfined {
        backgroundScope.keepDownloading(ModelDownload.VOCAL_SEPARATION, install, work)
        install.value = downloading(5)
        install.value = Failed(KaraokeInstallFailure.NETWORK)
        assertEquals(listOf("start VOCAL_SEPARATION"), work.calls)

        install.value = NotInstalled

        assertEquals(listOf("start VOCAL_SEPARATION", "cancel VOCAL_SEPARATION"), work.calls)
    }

    @Test
    fun `every model has its own work and notification`() {
        assertEquals(ModelDownload.entries.size, ModelDownload.entries.map { it.workName }.distinct().size)
        assertEquals(ModelDownload.entries.size, ModelDownload.entries.map { it.notificationId }.distinct().size)
    }

    private fun unconfined(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher(), testBody = block)

    private suspend fun run(restarted: Boolean): ModelDownloadOutcome =
        ModelDownloadTask(install) {
            resumed++
            install.value = downloading(0)
        }.run(restarted) { shown += it.downloadedBytes }

    private fun downloading(bytes: Long) = KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, bytes, 100)

    private class RecordingWork : ModelDownloadWork {
        val calls = mutableListOf<String>()

        override fun start(model: ModelDownload) {
            calls += "start $model"
        }

        override fun cancel(model: ModelDownload) {
            calls += "cancel $model"
        }
    }
}
