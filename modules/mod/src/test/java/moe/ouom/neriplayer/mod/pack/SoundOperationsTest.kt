package moe.ouom.neriplayer.mod.pack

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.FakeServices
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundOperationsTest {
    private val services = FakeServices()
    private val now = AtomicLong(100_000L)
    private val files = mapOf("a.ogg" to ByteArray(3), "big.wav" to ByteArray(1024 * 1024 + 1), "a.png" to ByteArray(1))
    private val operation = SoundOperations(services.device, now::get) { _, path -> files[path] }.all.getValue("ui.sound")
    private val mod = InstalledMod(ModManifestParser.parse(neri("")), "")

    private fun play(input: String) = runBlocking { operation.run(mod, Json.parseToJsonElement(input)) }.toString() == "true"
    private fun refusal(input: String) = assertThrows(IOException::class.java) { play(input) }.message

    @Test
    fun aSoundOfThePackageIsHeard() {
        assertEquals(ModPermission.Sound, operation.permission)
        assertTrue(play("""{"path":"/a.ogg"}""") && play("""{"path":"a.ogg","volume":0.5}"""))
        assertEquals(listOf("sound:3@1.0", "sound:3@0.5"), services.calls.toList())
    }

    @Test
    fun otherFilesAreRefused() {
        assertEquals("there is no file 'b.ogg' in this mod", refusal("""{"path":"b.ogg"}"""))
        assertEquals("'big.wav' is too large for a short sound, at most 1024 KB", refusal("""{"path":"big.wav"}"""))
        assertEquals("'a.png' is not a sound, use ogg, opus, mp3, m4a, aac, wav, flac", refusal("""{"path":"a.png"}"""))
        assertEquals("the volume must be between 0 and 1", refusal("""{"path":"a.ogg","volume":2}"""))
        assertEquals(emptyList<String>(), services.calls.toList())
    }

    @Test
    fun aModCannotRingWithoutEnd() {
        assertEquals(10, generateSequence { play("""{"path":"a.ogg"}""") }.takeWhile { it }.count())
        now.addAndGet(10_000L)
        assertTrue("ten seconds later it may again", play("""{"path":"a.ogg"}"""))
    }
}
