package moe.ouom.neriplayer.core.player.download.wiring

import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AudioDownloadManagerExecutionHostPortTest {
    private val registry = AudioDownloadManager.operationRegistry

    @After
    fun tearDown() {
        registry.endSongDownloadOperation(SONG_KEY, OPERATION_ID)
        registry.clearExecutionHostPaused(OPERATION_ID)
    }

    @Test
    fun `worker cancellation pauses the operation in the shared audio download registry`() {
        registry.beginSongDownloadOperation(SONG_KEY, OPERATION_ID, attemptId = 1L)

        assertTrue(AudioDownloadManagerExecutionHostPort.pauseOperationDownloadForExecutionHost(" $OPERATION_ID "))
        assertTrue(registry.isExecutionHostPaused(OPERATION_ID))
    }

    @Test
    fun `blank and unknown operations are left alone`() {
        assertFalse(AudioDownloadManagerExecutionHostPort.pauseOperationDownloadForExecutionHost(" "))
        assertFalse(AudioDownloadManagerExecutionHostPort.pauseOperationDownloadForExecutionHost(OPERATION_ID))
        assertFalse(registry.isExecutionHostPaused(OPERATION_ID))
    }

    private companion object {
        const val SONG_KEY = "netease:execution-host-port"
        const val OPERATION_ID = "execution-host-port-op"
    }
}
