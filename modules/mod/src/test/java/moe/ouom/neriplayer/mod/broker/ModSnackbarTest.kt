package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.dialog.ModDialogReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModSnackbarTest {
    private val dialogs = ModDialogReader { emptyList() }

    private fun read(json: String): ModSnackbar = SnackbarOperations.read(Json.parseToJsonElement(json), dialogs)
    private fun refused(json: String): String = assertThrows(IOException::class.java) { read(json) }.message.orEmpty()
    private fun millis(duration: String): Long = read("""{"text": "a", "duration": $duration}""").millis

    @Test
    fun aTextIsEnough() {
        assertEquals(ModSnackbar("Saved"), read("""{"text": "  Saved "}"""))
        assertEquals(ModSnackbar("Saved"), read("""{"text": "Saved", "action": " ", "icon": null, "duration": null, "tone": null}"""))
    }

    @Test
    fun aSnackbarStaysAsLongAsTheModSaysWithinLimits() {
        assertEquals(ModSnackbar.SHORT_MILLIS, millis("\"short\""))
        assertEquals(ModSnackbar.LONG_MILLIS, millis("\"long\""))
        assertEquals(2_500L, millis("2500.9"))
        assertEquals(ModSnackbar.MILLIS.first, millis("1"))
        assertEquals(ModSnackbar.MILLIS.last, millis("1e12"))
        for (wrong in listOf("0", "-1", "\"forever\"")) assertTrue("milliseconds" in refused("""{"text": "a", "duration": $wrong}"""))
    }

    @Test
    fun tonesAreKnownByName() {
        assertEquals(ModSnackbarTone.Error, read("""{"text": "a", "tone": "error"}""").tone)
        assertTrue("normal, success, warning, error" in refused("""{"text": "a", "tone": "loud"}"""))
    }

    @Test
    fun longTextsAreCut() {
        val long = read("""{"text": "${"a".repeat(500)}", "action": "${"b".repeat(50)}"}""")
        assertEquals(200 to 20, long.text.length to long.action?.length)
        assertEquals("a snackbar needs a text", refused("""{"text": " "}"""))
    }
}
