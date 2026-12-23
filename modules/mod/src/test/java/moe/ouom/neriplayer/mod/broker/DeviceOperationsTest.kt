package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import moe.ouom.neriplayer.mod.FakeServices
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceOperationsTest {
    private val services = FakeServices()
    private val now = AtomicLong(100_000L)
    private val log = mutableListOf<String>()
    private val operations = DeviceOperations(services.device, now::get) { _, message -> log += message }.all
    private val mod = InstalledMod(ModManifestParser.parse(neri("")), "")

    private fun send(name: String, input: String): JsonPrimitive =
        runBlocking { operations.getValue(name).run(mod, Json.parseToJsonElement(input)) } as JsonPrimitive

    private fun vibrate(pattern: String) = send("ui.vibrate", """{"pattern":$pattern}""").content == "true"
    private fun setVolume(value: Double) = send("player.setVolume", """{"value":$value}""").double

    @Test
    fun bothNeedTheirOwnPermission() {
        assertEquals(
            mapOf(
                "ui.vibrate" to ModPermission.Vibrate, "ui.haptics" to ModPermission.Vibrate,
                "player.volume" to ModPermission.Volume, "player.setVolume" to ModPermission.Volume
            ),
            operations.mapValues { it.value.permission }
        )
    }

    @Test
    fun whatTheModAsksForReachesThePhone() {
        assertTrue(vibrate("\"heavy\"") && vibrate("40") && vibrate("""{"curve":[{"strength":1,"ms":50}]}"""))
        assertEquals(listOf("vibrate:heavy", "vibrate:40", "vibrate:curve"), services.calls.toList())
        assertThrows(IOException::class.java) { vibrate("\"loud\"") }
    }

    @Test
    fun aModLearnsWhatThePhoneCanDo() {
        val phone = runBlocking { operations.getValue("ui.haptics").run(mod, JsonNull) }
        assertEquals("""{"on":true,"strength":true,"curve":false,"tuned":["click","thud"]}""", phone.toString())
    }

    @Test
    fun aModCannotKeepThePhoneVibrating() {
        assertEquals("three seconds in ten", listOf(true, true, true, false), List(4) { vibrate("1000") })
        now.addAndGet(9_999L)
        assertEquals(false, vibrate("\"tick\""))
        now.addAndGet(1L)
        assertEquals("short ones count too", 200, generateSequence { vibrate("1") }.takeWhile { it }.count())
        now.addAndGet(-50_000L)
        assertTrue("the clock was set back", vibrate("1"))
    }

    @Test
    fun theVolumeFallsFreelyButRisesStepByStep() {
        assertEquals(0.6, send("player.volume", "null").double, 0.0)
        assertEquals(0.2, setVolume(0.2), 0.0)
        assertEquals("one step of fifteen", 0.267, setVolume(1.0), 0.0)
        assertEquals("not twice in a second", 0.267, setVolume(1.0), 0.0)
        now.addAndGet(1_000L)
        assertEquals(0.333, setVolume(1.0), 0.0)
        assertEquals("nothing to change", 0.333, setVolume(0.333), 0.0)
        assertEquals(listOf("volume 0.6 -> 0.2", "volume 0.2 -> 0.267", "volume 0.267 -> 0.333"), log)
        for (wrong in listOf("-0.1", "1.01", "\"loud\"")) assertThrows(IOException::class.java) { send("player.setVolume", """{"value":$wrong}""") }
        assertThrows(IOException::class.java) { send("player.setVolume", "{}") }
    }

    @Test
    fun thereAreAtMostTenChangesInASecond() {
        services.volume = 15
        repeat(15) { setVolume((14 - it) / 15.0) }
        assertEquals(5, services.volume)
    }
}
