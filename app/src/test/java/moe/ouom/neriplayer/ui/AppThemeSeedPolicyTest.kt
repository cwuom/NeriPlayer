package moe.ouom.neriplayer.ui

import moe.ouom.neriplayer.mod.manifest.ModTheme
import moe.ouom.neriplayer.ui.playback.visual.PlaybackCoverSeed
import moe.ouom.neriplayer.ui.theme.biasCoverSeedTowardBlue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppThemeSeedPolicyTest {
    private val previousSample = PlaybackCoverSeed("https://img.example/a.jpg", "AA2200", "song-a")
    private val appliedPrevious = biasCoverSeedTowardBlue("AA2200")
    private val noPeek: (String) -> String? = { fail("不应再查取色缓存: $it"); null }

    private fun input(
        dynamic: Boolean = true,
        coverUrl: String? = "https://img.example/b.jpg",
        songKey: String? = "song-b",
        sampled: PlaybackCoverSeed? = previousSample,
        applied: String? = appliedPrevious
    ) = AppThemeSeedInput(
        dynamicColorEnabled = dynamic,
        defaultSeedHex = DEFAULT_SEED,
        visualCoverUrl = coverUrl,
        currentSongKey = songKey,
        sampledSeed = sampled,
        appliedCoverSeedHex = applied
    )

    @Test
    fun `a cached sample of the new cover is used in the frame the song switches`() {
        val peeked = mutableListOf<String>()
        val seed = resolveAppThemeSeed(input()) { url -> peeked += url; "00BB44" }

        assertEquals(listOf("https://img.example/b.jpg"), peeked)
        assertEquals(biasCoverSeedTowardBlue("00BB44"), seed.activeCoverSeedHex)
        assertEquals(biasCoverSeedTowardBlue("00BB44"), seed.seedHex)
        assertFalse(seed.useSystemDynamic)
    }

    @Test
    fun `an uncached new cover keeps the applied cover seed instead of the default seed`() {
        val seed = resolveAppThemeSeed(input()) { null }

        assertEquals(appliedPrevious, seed.activeCoverSeedHex)
        assertEquals(appliedPrevious, seed.seedHex)
        assertFalse(seed.useSystemDynamic)
    }

    @Test
    fun `the arrived sample replaces the held seed without another cache lookup`() {
        val arrived = PlaybackCoverSeed("https://img.example/b.jpg", "00BB44", "song-b")
        val seed = resolveAppThemeSeed(input(sampled = arrived), noPeek)

        assertEquals(biasCoverSeedTowardBlue("00BB44"), seed.seedHex)
        val sameSongOtherUrl = PlaybackCoverSeed("https://img.example/b-small.jpg", "3344CC", "song-b")
        assertEquals(
            biasCoverSeedTowardBlue("3344CC"),
            resolveAppThemeSeed(input(sampled = sameSongOtherUrl), noPeek).seedHex
        )
    }

    @Test
    fun `a song without a cover releases the held seed immediately`() {
        val seed = resolveAppThemeSeed(input(coverUrl = null), noPeek)

        assertNull(seed.activeCoverSeedHex)
        assertEquals(DEFAULT_SEED, seed.seedHex)
        assertTrue(seed.useSystemDynamic)
    }

    @Test
    fun `explicit theme ignores cached and held cover seeds`() {
        val seed = resolveAppThemeSeed(input(dynamic = false), noPeek)

        assertNull(seed.activeCoverSeedHex)
        assertEquals(DEFAULT_SEED, seed.seedHex)
        assertFalse(seed.useSystemDynamic)
    }

    @Test
    fun `a failed load or nothing applied yet falls back to the default seed`() {
        listOf(input(sampled = null), input(applied = null)).forEach { pending ->
            val seed = resolveAppThemeSeed(pending) { null }
            assertNull(seed.activeCoverSeedHex)
            assertEquals(DEFAULT_SEED, seed.seedHex)
            assertFalse(seed.useSystemDynamic)
        }
    }

    @Test
    fun aModReplacesTheColorUnlessTheCoverDecides() {
        val chosen = AppThemeSeed(seedHex = "4F6BED", useSystemDynamic = true, activeCoverSeedHex = null)
        val covered = chosen.copy(seedHex = "00BB44", useSystemDynamic = false, activeCoverSeedHex = "00BB44")
        assertEquals(chosen, chosen.withMod(null))
        assertEquals("a broken color changes nothing", chosen, chosen.withMod(ModTheme("red")))
        for (follow in listOf(true, false)) {
            assertEquals("C62828" to false, chosen.withMod(ModTheme("#c62828", follow)).run { seedHex to useSystemDynamic })
        }
        assertEquals("00BB44", covered.withMod(ModTheme("#c62828", followCover = true)).seedHex)
        assertEquals("C62828", covered.withMod(ModTheme("#c62828")).seedHex)
    }

    private companion object {
        const val DEFAULT_SEED = "112233"
    }
}
