package moe.ouom.neriplayer.core.player.download.runtime

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.source.DownloadSourceUnavailableException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.extension.ModLyrics
import moe.ouom.neriplayer.data.model.extension.ModStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ModDownloadSourceTest {
    private val song = SongItem(1, "n", "a", "b", 0, 0, null)
    private val platform = ResolvedDownloadSource("https://platform")

    private class Mods(val before: String? = null, val after: String? = null) : ModAudioProvider {
        override val revision = 0
        override val changesLyrics = false
        override suspend fun resolve(song: SongItem, quality: String) = stream("https://own")
        override fun canReplace(song: SongItem, unavailable: Boolean) = (if (unavailable) after else before) != null
        override suspend fun replace(song: SongItem, quality: String, unavailable: Boolean) =
            (if (unavailable) after else before)?.let(::stream)

        override suspend fun lyrics(song: SongItem): ModLyrics? = null
        override suspend fun changeLyrics(song: SongItem, kind: ModLyricKind, text: String): String? = null
        private fun stream(url: String) = ModStream(url, candidateUrls = listOf("$url/spare"), quality = "exhigh", sourceName = "m", cacheKey = "k", origin = "com.example.demo")
    }

    private fun url(mods: ModAudioProvider?, resolve: suspend () -> ResolvedDownloadSource?) =
        runBlocking { resolvePlatformSongWithMods(song, "exhigh", mods, resolve)?.url }

    @Test
    fun platformStaysFirstUnlessTheUserPrefersTheMod() {
        assertEquals("https://platform", url(null) { platform })
        assertEquals("https://platform", url(Mods(after = "https://mod")) { platform })
        assertEquals("https://mod", url(Mods(before = "https://mod")) { error("must not ask the platform") })
    }

    @Test
    fun refusedSongsGoToTheModAndKeepTheReasonOtherwise() {
        val refuse: suspend () -> ResolvedDownloadSource? = { throw DownloadSourceUnavailableException("refused") }
        assertEquals("https://mod", url(Mods(after = "https://mod"), refuse))
        assertEquals("https://mod", url(Mods(after = "https://mod")) { null })
        assertNull(url(Mods()) { null })
        assertThrows(DownloadSourceUnavailableException::class.java) { url(Mods(), refuse) }
    }

    @Test
    fun songOfAMissingModFailsForGood() {
        val own = runBlocking { resolveModSong(song, "exhigh", Mods()) }
        assertEquals("https://own", own.url)
        assertEquals(listOf("https://own/spare"), own.candidateUrls)
        assertThrows(DownloadSourceUnavailableException::class.java) {
            runBlocking { resolveModSong(song, "exhigh", mods = null) }
        }
    }
}
