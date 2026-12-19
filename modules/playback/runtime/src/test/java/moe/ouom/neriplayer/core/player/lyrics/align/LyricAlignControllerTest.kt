package moe.ouom.neriplayer.core.player.lyrics.align

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LYRIC_ALIGN_MANIFEST_NAME
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignReleaseServer
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class LyricAlignControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val release by lazy { LyricAlignReleaseServer(folder.root) }
    private val enabled = MutableStateFlow(false)

    /** 总控的方法都在主线程调用，这里用单线程代替 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    @After
    fun tearDown() {
        scope.cancel()
        release.close()
    }

    @Test
    fun `turning it on downloads the model once`() = controllerTest { controller ->
        release.publish()
        release.installRuntime()
        assertNull(controller.assets.first())

        controller.setEnabled(true)
        controller.awaitInstall { it == KaraokeInstallState.Installed }

        assertTrue(controller.state.first { it.enabled }.ready)
        assertNotNull(controller.assets.first { it != null })
        val downloads = release.requested.size

        controller.setEnabled(false)
        assertNull(controller.assets.first { it == null })
        controller.setEnabled(true)
        assertNotNull(controller.assets.first { it != null })
        assertEquals(downloads, release.requested.size)
    }

    @Test
    fun `a failed download is shown and can be tried again`() = controllerTest { controller ->
        controller.setEnabled(true)
        val failed = controller.awaitInstall { it is KaraokeInstallState.Failed }
        assertEquals(KaraokeInstallState.Failed(KaraokeInstallFailure.NOT_PUBLISHED), failed.install)

        release.publish()
        release.installRuntime()
        controller.download()

        controller.awaitInstall { it == KaraokeInstallState.Installed }
    }

    @Test
    fun `importing files turns it on without any download`() = controllerTest { controller ->
        release.publish()
        release.installRuntime()
        controller.importFiles(emptyList())
        assertFalse(enabled.value)

        controller.importFiles(release.picked(LYRIC_ALIGN_MANIFEST_NAME, "t.pte"))
        val failed = controller.awaitInstall { it is KaraokeInstallState.Failed }
        assertEquals(KaraokeInstallState.Failed(KaraokeInstallFailure.INCOMPLETE_FILES), failed.install)
        assertTrue(controller.state.first { it.enabled }.enabled)

        controller.importFiles(release.picked("pron.bin"))
        controller.awaitInstall { it == KaraokeInstallState.Installed }
        assertNotNull(controller.assets.first { it != null })
        assertTrue(release.requested.isEmpty())
    }

    @Test
    fun `importing only to calibrate leaves the switch alone`() = controllerTest { controller ->
        release.publish()
        release.installRuntime()
        controller.importFiles(release.picked(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin"), enable = false)
        controller.awaitInstall { it == KaraokeInstallState.Installed }

        assertFalse(controller.state.value.enabled)
        assertNull(controller.assets.first())
        assertNotNull(controller.installedAssets.first())
    }

    @Test
    fun `chosen files are opened through the system`() = controllerTest { controller ->
        release.publish()
        release.installRuntime()
        val uri = mock(Uri::class.java)
        val resolver = mock(ContentResolver::class.java)
        `when`(resolver.openInputStream(uri)).thenReturn(release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin").open())

        controller.importFrom(resolver, listOf(uri))

        controller.awaitInstall { it == KaraokeInstallState.Installed }
    }

    @Test
    fun `turning it off stops a running download`() = controllerTest { controller ->
        release.publish()
        release.installRuntime()
        release.stalled = "t.pte"
        controller.setEnabled(true)
        controller.awaitInstall { it is KaraokeInstallState.Downloading && it.downloadedBytes > 0 }

        controller.setEnabled(false)

        controller.awaitInstall { it == KaraokeInstallState.NotInstalled }
        assertFalse(controller.state.first { !it.enabled }.ready)

        release.stalled = null
        controller.setEnabled(true)
        controller.awaitInstall { it == KaraokeInstallState.Installed }
    }

    @Test
    fun `deleting turns it off and frees the space`() = controllerTest { controller ->
        release.publish()
        release.installRuntime()
        controller.setEnabled(true)
        controller.awaitInstall { it == KaraokeInstallState.Installed }

        controller.delete()

        controller.awaitInstall { it == KaraokeInstallState.NotInstalled }
        assertFalse(controller.state.first { !it.enabled }.ready)
        while (release.installer().installed() != null) delay(5)
    }

    @Test
    fun `a setting restored from another device waits for the user before downloading`() {
        enabled.value = true
        controllerTest { controller ->
            release.publish()
            assertEquals(KaraokeInstallState.NotInstalled, controller.state.value.install)
            assertNull(controller.assets.first())
            assertTrue(release.requested.isEmpty())
        }
    }

    @Test
    fun `nothing is answered before the installed files have been checked`() = runBlocking {
        enabled.value = true
        val controller = newController()
        val answer = async { controller.assets.first() }
        delay(50)
        assertFalse(answer.isCompleted)
        assertEquals(KaraokeInstallState.Unknown, controller.state.value.install)

        controller.start()

        assertNull(withTimeout(TIMEOUT_MS) { answer.await() })
    }

    @Test
    fun `an unsupported device can neither turn it on nor download`() = controllerTest(abi = null) { controller ->
        controller.setEnabled(true)
        controller.download()

        assertEquals(LyricAlignSetup(supported = false, install = KaraokeInstallState.NotInstalled), controller.state.value)
        assertFalse(enabled.value)
        assertTrue(release.requested.isEmpty())
    }

    private fun controllerTest(
        abi: String? = LyricAlignReleaseServer.ABI,
        body: suspend (LyricAlignController) -> Unit
    ) = runBlocking {
        withTimeout(TIMEOUT_MS) {
            val controller = newController(abi)
            controller.start()
            controller.awaitInstall { it != KaraokeInstallState.Unknown }
            body(controller)
        }
    }

    private fun newController(abi: String? = LyricAlignReleaseServer.ABI) =
        LyricAlignController(scope, Dispatchers.IO, release.installer(abi), enabled) { enabled.value = it }

    private suspend fun LyricAlignController.awaitInstall(condition: (KaraokeInstallState) -> Boolean) =
        state.first { condition(it.install) }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
