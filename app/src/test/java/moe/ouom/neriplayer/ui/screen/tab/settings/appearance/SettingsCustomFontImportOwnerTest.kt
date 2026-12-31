package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.settings.font.AppFontImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SettingsCustomFontImportOwnerTest {
    @Test
    fun `ignores null uri without calling import or callbacks`() = runTest {
        var importCalls = 0
        val messages = mutableListOf<String>()
        val owner = CustomFontImportOwner(
            importFont = {
                importCalls++
                AppFontImportResult.IoError
            },
            onImported = { _, _ -> error("should not be called") },
            onMessage = { messages += it },
            formatMessage = { "msg" }
        )

        owner.acceptPickerResult(null)

        assertEquals(0, importCalls)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `emits imported callback and message on success and skips callback on errors`() = runTest {
        val uri = mock(Uri::class.java)
        val imported = mutableListOf<Pair<String, String>>()
        val messages = mutableListOf<String>()
        var nextResult: AppFontImportResult = AppFontImportResult.Success("/managed/font_1.ttf", "MyFont.ttf")

        val owner = CustomFontImportOwner(
            importFont = { nextResult },
            onImported = { path, name -> imported += path to name },
            onMessage = { messages += it },
            formatMessage = { result ->
                when (result) {
                    is AppFontImportResult.Success -> "ok:${result.displayName}"
                    AppFontImportResult.UnsupportedFormat -> "bad-format"
                    AppFontImportResult.FileTooLarge -> "too-large"
                    AppFontImportResult.InvalidFont -> "invalid"
                    AppFontImportResult.IoError -> "io"
                }
            }
        )

        owner.acceptPickerResult(uri)
        nextResult = AppFontImportResult.UnsupportedFormat
        owner.acceptPickerResult(uri)
        nextResult = AppFontImportResult.FileTooLarge
        owner.acceptPickerResult(uri)
        nextResult = AppFontImportResult.InvalidFont
        owner.acceptPickerResult(uri)
        nextResult = AppFontImportResult.IoError
        owner.acceptPickerResult(uri)

        assertEquals(listOf("/managed/font_1.ttf" to "MyFont.ttf"), imported)
        assertEquals(listOf("ok:MyFont.ttf", "bad-format", "too-large", "invalid", "io"), messages)
    }

    @Test
    fun `drops reentrant picker calls while an import is in flight`() = runTest {
        val uri = mock(Uri::class.java)
        val gate = CompletableDeferred<AppFontImportResult>()
        var importCalls = 0
        val owner = CustomFontImportOwner(
            importFont = {
                importCalls++
                gate.await()
            },
            onImported = { _, _ -> },
            onMessage = { },
            formatMessage = { "ok" }
        )

        val first = async { owner.acceptPickerResult(uri) }
        testScheduler.runCurrent()
        owner.acceptPickerResult(uri)
        assertEquals(1, importCalls)

        gate.complete(AppFontImportResult.Success("/managed/font.ttf", "Font.ttf"))
        first.await()

        owner.acceptPickerResult(uri)
        assertEquals(2, importCalls)
    }
}
