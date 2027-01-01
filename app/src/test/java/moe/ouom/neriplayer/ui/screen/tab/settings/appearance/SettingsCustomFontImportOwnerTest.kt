package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.content.res.Resources
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.font.AppFontImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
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
            onPersist = { _, _ -> error("should not be called") },
            onMessage = { messages += it },
            formatMessage = { "msg" }
        )

        owner.acceptPickerResult(null)

        assertEquals(0, importCalls)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `persists before pruning old fonts and emits message on success or errors`() = runTest {
        val uri = mock(Uri::class.java)
        val events = mutableListOf<String>()
        var nextResult: AppFontImportResult = AppFontImportResult.Success("/managed/font_new.ttf", "MyFont.ttf")

        val owner = CustomFontImportOwner(
            importFont = { nextResult },
            onPersist = { path, name -> events += "persist:$path:$name" },
            readPreviousPath = { "/managed/font_old.ttf" },
            onPruneOld = { keep, prev -> events += "prune:$keep:$prev" },
            onMessage = { events += "msg:$it" },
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

        assertEquals(
            listOf(
                "persist:/managed/font_new.ttf:MyFont.ttf",
                "prune:/managed/font_new.ttf:/managed/font_old.ttf",
                "msg:ok:MyFont.ttf",
                "msg:bad-format",
                "msg:too-large",
                "msg:invalid",
                "msg:io"
            ),
            events
        )
    }

    @Test
    fun `rolls back newly imported file and keeps old font when persistence fails`() = runTest {
        val uri = mock(Uri::class.java)
        val events = mutableListOf<String>()
        val owner = CustomFontImportOwner(
            importFont = { AppFontImportResult.Success("/managed/font_new.ttf", "MyFont.ttf") },
            onPersist = { _, _ -> throw IllegalStateException("disk full") },
            readPreviousPath = { "/managed/font_old.ttf" },
            onPruneOld = { _, _ -> events += "prune" },
            onRollbackNew = { newPath -> events += "rollback:$newPath" },
            onMessage = { events += "msg:$it" },
            formatMessage = { result -> if (result == AppFontImportResult.IoError) "io" else "other" }
        )

        owner.acceptPickerResult(uri)

        assertEquals(listOf("rollback:/managed/font_new.ttf", "msg:io"), events)
    }

    @Test
    fun `drops reentrant picker and reset calls while an import is in flight`() = runTest {
        val uri = mock(Uri::class.java)
        val gate = CompletableDeferred<AppFontImportResult>()
        var importCalls = 0
        var resetCalls = 0
        val owner = CustomFontImportOwner(
            importFont = {
                importCalls++
                gate.await()
            },
            onPersist = { _, _ -> },
            onClearPersisted = { resetCalls++ },
            onMessage = { },
            formatMessage = { "ok" },
            formatResetMessage = { "reset" }
        )

        val first = async { owner.acceptPickerResult(uri) }
        testScheduler.runCurrent()
        owner.acceptPickerResult(uri)
        owner.resetFont()
        assertEquals(1, importCalls)
        assertEquals(0, resetCalls)

        gate.complete(AppFontImportResult.Success("/managed/font.ttf", "Font.ttf"))
        first.await()

        owner.resetFont()
        assertEquals(1, resetCalls)
    }

    @Test
    fun `resetFont clears persisted setting before cleaning up captured previous file`() = runTest {
        val events = mutableListOf<String>()
        var currentPath: String? = "/managed/font_active.otf"
        val owner = CustomFontImportOwner(
            importFont = { AppFontImportResult.IoError },
            onPersist = { _, _ -> },
            readPreviousPath = { currentPath },
            onClearPersisted = {
                events += "clearPersisted"
                currentPath = null
            },
            onCleanupAfterReset = { previousPath ->
                events += "cleanup:$previousPath"
            },
            onMessage = { events += "msg:$it" },
            formatMessage = { "unused" },
            formatResetMessage = { "reset-done" }
        )

        owner.resetFont()

        assertEquals(
            listOf("clearPersisted", "cleanup:/managed/font_active.otf", "msg:reset-done"),
            events
        )
    }

    @Test
    fun `serializes import persist and prune across distinct owners`() = runTest {
        val uriA = mock(Uri::class.java)
        val uriB = mock(Uri::class.java)
        val persistAStarted = CompletableDeferred<Unit>()
        val releasePersistA = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        var persistedPath: String? = null

        val ownerA = CustomFontImportOwner(
            importFont = {
                events += "importA"
                AppFontImportResult.Success("/managed/font_a.ttf", "FontA.ttf")
            },
            onPersist = { path, _ ->
                events += "persistA"
                persistAStarted.complete(Unit)
                releasePersistA.await()
                persistedPath = path
            },
            readPreviousPath = { persistedPath },
            onPruneOld = { keep, prev -> events += "pruneA:$keep:$prev" },
            onMessage = { events += "msgA:$it" },
            formatMessage = { "okA" }
        )
        val ownerB = CustomFontImportOwner(
            importFont = {
                events += "importB"
                AppFontImportResult.Success("/managed/font_b.otf", "FontB.otf")
            },
            onPersist = { path, _ ->
                events += "persistB"
                persistedPath = path
            },
            readPreviousPath = { persistedPath },
            onPruneOld = { keep, prev -> events += "pruneB:$keep:$prev" },
            onMessage = { events += "msgB:$it" },
            formatMessage = { "okB" }
        )

        val jobA = async { ownerA.acceptPickerResult(uriA) }
        persistAStarted.await()

        val jobB = async { ownerB.acceptPickerResult(uriB) }
        testScheduler.runCurrent()
        assertEquals(listOf("importA", "persistA"), events)

        releasePersistA.complete(Unit)
        jobA.await()
        jobB.await()

        assertEquals(
            listOf(
                "importA",
                "persistA",
                "pruneA:/managed/font_a.ttf:null",
                "importB",
                "persistB",
                "pruneB:/managed/font_b.otf:/managed/font_a.ttf"
            ),
            events.filterNot { it.startsWith("msg") }
        )
        assertTrue("msgA:okA" in events)
        assertTrue("msgB:okB" in events)
        assertEquals("/managed/font_b.otf", persistedPath)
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
