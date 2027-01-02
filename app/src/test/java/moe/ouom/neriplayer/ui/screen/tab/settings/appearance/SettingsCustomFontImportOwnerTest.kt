package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.content.res.Resources
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.font.AppFontImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import java.io.IOException

class SettingsCustomFontImportOwnerTest {
    private val uri = mock(Uri::class.java)
    private val events = mutableListOf<String>()

    private fun owner(
        clearFont: suspend () -> Unit = { events += "clear" },
        importFont: suspend (Uri) -> AppFontImportResult
    ) = CustomFontImportOwner(
        importFont = importFont,
        clearFont = clearFont,
        onMessage = { events += it },
        formatMessage = { if (it is AppFontImportResult.Success) "ok:${it.displayName}" else "failed" },
        formatResetMessage = { "reset" }
    )

    @Test
    fun `closing the picker without a choice does nothing`() = runTest {
        owner { error("must not import") }.acceptPickerResult(null)

        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `every import ends with one message`() = runTest {
        val results = ArrayDeque(listOf(AppFontImportResult.Success("/managed/font.ttf", "MyFont.ttf"), AppFontImportResult.InvalidFont))
        val owner = owner { results.removeFirst() }

        repeat(2) { owner.acceptPickerResult(uri) }

        assertEquals(listOf("ok:MyFont.ttf", "failed"), events)
    }

    @Test
    fun `a running import is visible and keeps other requests out`() = runTest {
        val gate = CompletableDeferred<AppFontImportResult>()
        var importCalls = 0
        val owner = owner {
            importCalls++
            gate.await()
        }

        val first = async { owner.acceptPickerResult(uri) }
        testScheduler.runCurrent()
        assertTrue(owner.importing)
        owner.acceptPickerResult(uri)
        owner.resetFont()
        assertEquals(1, importCalls)
        assertEquals(emptyList<String>(), events)

        gate.complete(AppFontImportResult.Success("/managed/font.ttf", "Font.ttf"))
        first.await()
        assertFalse(owner.importing)

        owner.resetFont()
        assertEquals(listOf("ok:Font.ttf", "clear", "reset"), events)
    }

    @Test
    fun `a cancelled import says nothing and frees the buttons`() = runTest {
        val owner = owner { awaitCancellation() }
        val job = launch { owner.acceptPickerResult(uri) }
        testScheduler.runCurrent()

        job.cancelAndJoin()

        assertFalse(owner.importing)
        owner.resetFont()
        assertEquals(listOf("clear", "reset"), events)
    }

    @Test
    fun `a failed reset does not claim success and can be tried again`() = runTest {
        var failing = true
        val owner = owner(clearFont = { if (failing) throw IOException("disk full") }) { error("must not import") }

        assertTrue(runCatching { owner.resetFont() }.exceptionOrNull() is IOException)
        assertEquals(emptyList<String>(), events)

        failing = false
        owner.resetFont()
        assertEquals(listOf("reset"), events)
    }

    @Test
    fun `formats feedback messages using provided Resources instance`() {
        val resources = mock(Resources::class.java).also {
            doReturn("Applied: Demo.otf").`when`(it).getString(CoreCommonR.string.settings_custom_font_applied, "Demo.otf")
            doReturn("Bad format").`when`(it).getString(CoreCommonR.string.settings_custom_font_error_format)
            doReturn("Too large").`when`(it).getString(CoreCommonR.string.settings_custom_font_error_too_large)
            doReturn("Invalid").`when`(it).getString(CoreCommonR.string.settings_custom_font_error_invalid)
            doReturn("IO error").`when`(it).getString(CoreCommonR.string.settings_custom_font_error_io)
        }

        assertEquals(
            "Applied: Demo.otf",
            customFontImportFeedbackMessage(resources, AppFontImportResult.Success("/managed/a.otf", "Demo.otf"))
        )
        assertEquals("Bad format", customFontImportFeedbackMessage(resources, AppFontImportResult.UnsupportedFormat))
        assertEquals("Too large", customFontImportFeedbackMessage(resources, AppFontImportResult.FileTooLarge))
        assertEquals("Invalid", customFontImportFeedbackMessage(resources, AppFontImportResult.InvalidFont))
        assertEquals("IO error", customFontImportFeedbackMessage(resources, AppFontImportResult.IoError))
    }
}
