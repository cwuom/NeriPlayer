package moe.ouom.neriplayer.core.player.lyrics.align.assets

import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricAlignManifestTest {
    private val hash = "ab".repeat(32)

    @Test
    fun `a complete manifest lists both models and the pronunciation table`() {
        val manifest = usable(manifest(models = """"standard":${file("s.pte")},"light":${file("t.pte")}"""))

        assertEquals("s.pte", manifest.modelFor(LyricAlignTier.STANDARD).name)
        assertEquals("t.pte", manifest.modelFor(LyricAlignTier.LIGHT).name)
        assertEquals("pron.bin", manifest.pronunciation.name)
        assertEquals(ScoreLayout(127, voiced = false), manifest.scores)
        assertEquals("rt.zip", manifest.runtimePackages["arm64-v8a"]?.name)
    }

    @Test
    fun `one published model serves every device`() {
        val manifest = usable(manifest(models = """"light":${file("t.pte")}"""))

        assertEquals("t.pte", manifest.modelFor(LyricAlignTier.STANDARD).name)
    }

    @Test
    fun `models that hear whether anyone is singing say so`() {
        val scores = usable(manifest(schema = 2, voicing = true)).scores

        assertEquals(ScoreLayout(127, voiced = true), scores)
        assertEquals(128, scores.columns)
        assertEquals(127, usable(manifest(schema = 2)).scores.columns)
    }

    @Test
    fun `a second model is optional`() {
        assertNull(usable(manifest()).second)
        assertEquals("c.pte", usable(manifest(second = file("c.pte"))).second?.name)
        listOf("""{"file":"../c.pte","size":5,"sha256":"$hash"}""", "\"c.pte\"", "null").forEach {
            assertEquals(it, LyricAlignManifestResult.Invalid, parse(manifest(second = it)))
        }
    }

    @Test
    fun `a manifest for a newer app is told apart from a broken one`() {
        assertEquals(LyricAlignManifestResult.NeedsNewerApp, parse(manifest(schema = 3)))
        assertEquals(LyricAlignManifestResult.NeedsNewerApp, parse("""{"schema":3}"""))
        assertEquals(LyricAlignManifestResult.NeedsNewerApp, parse(manifest(runtime = "other")))
        listOf(
            "not json", "{}", """{"schema":1}""", manifest(schema = 0), manifest(models = ""), manifest(symbols = 1), manifest(symbols = 300),
            manifest(pronunciation = """{"file":"../pron.bin","size":5,"sha256":"$hash"}"""),
            manifest(models = """"light":{"file":"t.pte","size":0,"sha256":"$hash"}""")
        ).forEach { assertEquals(it, LyricAlignManifestResult.Invalid, parse(it)) }
    }

    @Test
    fun `slow phones and phones short of memory get the light model`() {
        assertEquals(LyricAlignTier.STANDARD, profile(maxKhz = 2_800_000, memoryMb = 8_000).lyricAlignTier())
        assertEquals(LyricAlignTier.LIGHT, profile(maxKhz = 2_000_000, memoryMb = 8_000).lyricAlignTier())
        assertEquals(LyricAlignTier.LIGHT, profile(maxKhz = 2_800_000, memoryMb = 2_000).lyricAlignTier())
        assertEquals(LyricAlignTier.LIGHT, KaraokeDeviceProfile(emptyList(), 8, 8_000, "test", "arm64-v8a").lyricAlignTier())
    }

    private fun profile(maxKhz: Int, memoryMb: Int) =
        KaraokeDeviceProfile(listOf(1_800_000, maxKhz), 2, memoryMb, "test", "arm64-v8a")

    private fun usable(text: String) = (parse(text) as LyricAlignManifestResult.Usable).manifest

    private fun parse(text: String) = parseLyricAlignManifest(text, supportedRuntimeId = "rt")

    private fun file(name: String) = """{"file":"$name","size":5,"sha256":"$hash"}"""

    private fun manifest(
        schema: Int = 1,
        runtime: String = "rt",
        models: String = """"light":${file("t.pte")}""",
        pronunciation: String = file("pron.bin"),
        symbols: Int = 127,
        voicing: Boolean? = null,
        second: String? = null
    ) = """{"schema":$schema,"runtime":{"id":"$runtime","packages":{"arm64-v8a":${file("rt.zip")}}},""" +
        """"models":{$models},"pronunciation":$pronunciation,"symbols":$symbols""" +
        voicing?.let { ""","voicing":$it""" }.orEmpty() + second?.let { ""","second":$it""" }.orEmpty() + "}"
}
