package moe.ouom.neriplayer.ui.bigscreen.library

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportUiResult
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "en")
class BigScanMessageTest {
    private fun message(imported: Int, failed: Int) =
        bigScanMessage(ApplicationProvider.getApplicationContext<Application>().resources, LocalAudioImportUiResult(imported, failed))

    @Test
    fun `added, already there and failed are told apart`() {
        val texts = listOf(message(imported = 3, failed = 0), message(imported = 0, failed = 0), message(imported = 0, failed = 3))
        assertEquals(texts.toString(), 3, texts.toSet().size)
    }
}
