package moe.ouom.neriplayer.data.model.playback.spatial

import org.junit.Assert.assertEquals
import org.junit.Test

class SpatialTasteTest {
    private fun sharedOf(raw: String?): SpatialTaste = SpatialTastesCodec.decode(raw).shared

    @Test
    fun everyChoiceSurvivesSaving() {
        val taste = SpatialTaste(SpatialWay.AUTO, false, 1f, -2f, 3f, -4f, 5f, -6f, 0.5f, 1.5f, 0.3f, 0f, 0.7f, -1f, 2f, 1.08f)
        val tastes = SpatialTastes(taste, mapOf("Enco X3" to SpatialTaste(high = -2f), "AirPods \"Pro\"" to SpatialTaste(voice = 1f)))
        assertEquals(tastes, SpatialTastesCodec.decode(SpatialTastesCodec.encode(tastes)))
    }

    @Test
    fun missingOrBrokenDataMeansTheDefaults() {
        for (raw in listOf(null, "", "{broken", "[]", "{}", """{"way":"FUTURE","later":1}""", """{"voice":"loud"}""")) {
            assertEquals(raw, SpatialTastes(), SpatialTastesCodec.decode(raw))
        }
        assertEquals(SpatialTaste(voice = 2f), sharedOf("""{"voice":2.0}"""))
        assertEquals("one broken part leaves the other alone", SpatialTastes(SpatialTaste(voice = 2f)), SpatialTastesCodec.decode("""{"voice":2.0,"headphones":[1]}"""))
    }

    @Test
    fun whatAnOlderVersionSavedIsKept() {
        val saved = """{"way":"PLAIN","calibrate":false,"voice":2.0,"centre":0.85,"correction":0.5,"tone":0.1}"""
        val old = SpatialTaste(SpatialWay.PLAIN, calibrate = false, voice = 2f, centre = 0.85f, tone = 0.5f)
        assertEquals(SpatialTastes(old), SpatialTastesCodec.decode(saved))
        assertEquals("every pair of headphones starts from it", old, SpatialTastesCodec.decode(saved).of("Enco X3"))
        assertEquals("six parts is the default now", SpatialWay.PLACED, sharedOf("""{"voice":2.0}""").way)
    }

    @Test
    fun wildValuesAreBroughtBack() {
        val wild = SpatialTaste(
            voice = 40f, drums = -40f, low = Float.NaN, centre = 3f, behind = 9f, drumsBehind = -1f, open = Float.NaN, tone = Float.POSITIVE_INFINITY, balance = Float.NEGATIVE_INFINITY, room = Float.NaN,
            head = Float.NaN
        )
        assertEquals(SpatialTaste(voice = 6f, drums = -6f, behind = 2f, tone = 1f, balance = -6f), wild.normalized())
        assertEquals(SpatialTaste(), SpatialTaste(tone = Float.NaN).normalized())
        assertEquals(listOf(0.85f, 1.15f), listOf(0f, 9f).map { SpatialTaste(head = it).normalized().head })
        assertEquals(SpatialTaste(high = 6f), SpatialTastesCodec.decode("""{"headphones":{"a":{"high":99}}}""").of("a"))
    }

    @Test
    fun everyPairOfHeadphonesKeepsItsOwn() {
        val quiet = SpatialTaste(high = -3f)
        val wide = SpatialTaste(open = 2f)
        val tastes = SpatialTastes().with("Enco X3", quiet).with("AirPods", wide)
        assertEquals(listOf(quiet, wide, SpatialTaste(), SpatialTaste()), listOf("Enco X3", "AirPods", "others", null).map(tastes::of))
        val shared = tastes.with(null, SpatialTaste(voice = 1f))
        assertEquals("what is shared does not touch the others", quiet, shared.of("Enco X3"))
        assertEquals(SpatialTaste(voice = 1f), shared.of("others"))
    }

    @Test
    fun theHeadIsTheSameForEveryPair() {
        val tastes = SpatialTastes(SpatialTaste(voice = 1f)).with("Enco X3", SpatialTaste(high = -3f)).withHead(1.1f)
        assertEquals(SpatialTaste(high = -3f, head = 1.1f), tastes.of("Enco X3"))
        assertEquals(SpatialTaste(voice = 1f, head = 1.1f), tastes.of("AirPods"))
        assertEquals("what was saved before has the usual size", 1f, sharedOf("""{"voice":2.0}""").head)
    }

    @Test
    fun thePairLeftAloneLongestIsForgotten() {
        val many = (1..20).fold(SpatialTastes()) { tastes, n -> tastes.with("pair $n", SpatialTaste(voice = 1f)) }.with("pair 1", SpatialTaste(voice = 2f)).with("new", SpatialTaste(voice = 3f))
        assertEquals(20, many.own.size)
        assertEquals(listOf(SpatialTaste(voice = 2f), SpatialTaste(), SpatialTaste(voice = 3f)), listOf("pair 1", "pair 2", "new").map(many::of))
    }
}
