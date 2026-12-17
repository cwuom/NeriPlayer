package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import org.junit.Assert.assertEquals
import org.junit.Test

class KaraokeNpuChoiceTest {
    private val downloading = KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, 5, 10)

    @Test
    fun `a refresh keeps a download that is still running and shows the result once it has ended`() {
        val status = KaraokeNpuStatus(install = downloading)

        assertEquals(downloading, status.refreshed(setOf("m"), "m", 0L, keepRunning = true).install)
        assertEquals(KaraokeInstallState.Installed, status.refreshed(setOf("m"), "m", 0L, keepRunning = false).install)
        assertEquals(KaraokeInstallState.NotInstalled, downloading.refreshed(installed = false, keepRunning = false))
    }
}
