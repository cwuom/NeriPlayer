package moe.ouom.neriplayer.core.download.execution

import moe.ouom.neriplayer.core.download.resource.permit.DownloadTransferPermitRegistry
import moe.ouom.neriplayer.core.player.download.network.DownloadParallelismController
import moe.ouom.neriplayer.core.player.download.network.DownloadParallelismSnapshot
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadTransferCycle
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal class SingleTransferSlot(context: android.content.Context) {
    val permits = DownloadTransferPermitRegistry(maxParallelism = 1)
    private val settings = mock(DownloadParallelismController::class.java).also {
        `when`(it.snapshot(context)).thenReturn(DownloadParallelismSnapshot(1, 1L))
    }
    val cycle = AudioDownloadTransferCycle(permits, lazyOf(settings))
}
