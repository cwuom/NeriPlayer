package moe.ouom.neriplayer.mod.haptic

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.authoring.script.ApiEntry
import moe.ouom.neriplayer.mod.authoring.script.ScriptApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HapticReaderTest {
    private fun read(text: String) = HapticReader.read(Json.parseToJsonElement(text))
    private fun touches(text: String) = (read(text) as ModVibration.Touches).touches
    private fun refusal(text: String): String = assertThrows(text, IOException::class.java) { read(text) }.message.orEmpty()

    @Test
    fun aNameIsOneTouchOrAReadySequence() {
        assertEquals(listOf(HapticTouch(HapticFeel.Tick)), touches("\"tick\""))
        assertEquals(listOf(HapticTouch(HapticFeel.Thud), HapticTouch(HapticFeel.Thud, 0.6f, 120L)), touches("\"heartbeat\""))
        assertTrue(refusal("\"loud\"").contains("heartbeat"))
    }

    @Test
    fun namesCanBeWeakenedDelayedAndMixed() {
        assertEquals(
            listOf(
                HapticTouch(HapticFeel.Tick, 0.4f), HapticTouch(HapticFeel.Thud, 0.5f, 100L), HapticTouch(HapticFeel.Thud, 0.3f, 120L),
                HapticTouch(HapticFeel.Heavy)
            ),
            touches("""[{"feel":"tick","strength":0.4},{"feel":"heartbeat","strength":0.5,"after":100},"heavy"]""")
        )
        assertEquals("nothing is too weak to feel", 0.05f, touches("""{"feel":"click","strength":0}""").single().strength)
    }

    @Test
    fun lengthsStayAsTheyAre() {
        assertEquals(listOf(40L), (read("40") as ModVibration.Pattern).millis)
        assertEquals(listOf(60L, 80L, 60L), (read("[60, 80.4, 60]") as ModVibration.Pattern).millis)
    }

    @Test
    fun aCurveMovesFromPointToPoint() {
        val curve = read("""{"curve":[{"strength":1,"sharpness":0.2,"ms":40},{"strength":0,"ms":25}]}""") as ModVibration.Curve
        assertEquals(listOf(HapticPoint(1f, 0.2f, 40L), HapticPoint(0f, 0.5f, 25L)), curve.points)
        assertEquals(listOf(0.25f, 0.5f, 0.75f, 1f, 0.5f, 0f), curve.steps())
        val odd = ModVibration.Curve(List(4) { HapticPoint(1f, 0f, 15L) })
        assertEquals("rounding does not add up", 6, odd.steps().size)
    }

    @Test
    fun whatIsWrongIsRefused() {
        val wrong = listOf(
            "null", "{}", "[]", "true", "0", "-5", "[60, 0, 60]", "[\"a\"]", "[1, \"click\"]", "[[\"click\"]]",
            """{"feel":"click","strength":1.1}""", """{"feel":"click","strength":"1"}""", """{"feel":"click","after":-1}""", """{"feel":"click","after":"a"}""",
            """{"curve":[]}""", """{"curve":1}""", """{"curve":[1]}""", """{"curve":[{"ms":50}]}""", """{"curve":[{"strength":1}]}""", """{"curve":[{"strength":1,"ms":5}]}"""
        )
        wrong.forEach { assertTrue(it, refusal(it).isNotEmpty()) }
    }

    @Test
    fun nothingLastsTooLong() {
        fun many(count: Int, part: String) = List(count) { part }.joinToString(",", "[", "]")
        read("1000"); read(many(16, "20")); read(many(16, "\"tick\"")); read("[500, 1000, 500]")
        val long = listOf(
            "1001", many(17, "20"), many(17, "\"tick\""), "[600, 100, 600]", "[100, 1900, 100]", many(3, "\"swell\""),
            """["click",{"feel":"click","after":1990}]""", """{"curve":[{"strength":1,"ms":1010}]}"""
        )
        long.forEach { assertTrue(it, "up to 16 parts" in refusal(it)) }
    }

    /** 两个这么大的数加在一起会变成负数，看上去就不长了 */
    @Test
    fun hugeLengthsDoNotAddUpToNothing() {
        val half = "4611686018427387904"
        val huge = listOf(
            """{"curve":[{"strength":1,"ms":$half},{"strength":1,"ms":$half}]}""", "[$half, 1, $half]",
            """[{"feel":"click","after":$half},{"feel":"click","after":$half}]"""
        )
        huge.forEach { assertTrue(it, "up to 16 parts" in refusal(it)) }
        read("""{"curve":[{"strength":1,"ms":50},{"strength":0,"ms":50}]}""")
    }

    @Test
    fun onlyTheVibrationIsCounted() {
        assertEquals(120L, HapticReader.buzz(read("[60, 500, 60]")))
        assertEquals("a tick counts a little more than it lasts", 15L, HapticReader.buzz(read("\"tick\"")))
        assertEquals(160L, HapticReader.buzz(read("\"heartbeat\"")))
        assertEquals(50L, HapticReader.buzz(read("""{"curve":[{"strength":1,"ms":50}]}""")))
    }

    @Test
    fun everyNameIsDocumentedAndFits() {
        val api = ScriptApi.parse(File(System.getProperty("neri.mod.assets"), "api.json").readText())
        assertEquals(HapticReader.names, api.words("#vibrations").map(ApiEntry::name))
        HapticReader.names.forEach { read("\"$it\"") }
        HapticFeel.entries.forEach { feel -> assertTrue(feel.id, feel.steps.all { it in 0f..1f } && feel.peak >= 0.25f) }
        val types = File(System.getProperty("neri.mod.assets"), "neri-mod.d.ts").readText().substringAfter("  type Feel =").substringBefore("\n\n")
        assertEquals(HapticReader.names, Regex("'(\\w+)'").findAll(types).map { it.groupValues[1] }.toList())
    }
}
