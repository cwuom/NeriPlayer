package moe.ouom.neriplayer.core.player.download.runtime

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.source.DownloadSourceUnavailableException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.extension.ModFileInfo
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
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

    private class Mods(val before: String? = null, val after: String? = null, val answer: ModStream? = null) : ModAudioProvider {
        override val revision = 0
        override val changesLyrics = false
        val asked = mutableListOf<Pair<String, ModUrlRequest>>()
        override fun qualityFor(song: SongItem, general: String, use: ModQualityUse) = if (use == ModQualityUse.Download) "mod:master" else general
        override suspend fun resolve(song: SongItem, quality: String, request: ModUrlRequest): ModStream {
            asked += quality to request
            return answer ?: stream("https://own")
        }

        override fun canReplace(song: SongItem, unavailable: Boolean) = (if (unavailable) after else before) != null
        override suspend fun replace(song: SongItem, quality: String, unavailable: Boolean) =
            answer ?: (if (unavailable) after else before)?.let(::stream)

        override suspend fun lyrics(song: SongItem): ModLyrics? = null
        override suspend fun changeLyrics(song: SongItem, kind: ModLyricKind, text: String): String? = null
        private fun stream(url: String) = ModStream(url, candidateUrls = listOf("$url/spare"), quality = "exhigh", sourceName = "m", cacheKey = "k", origin = "com.example.demo")
    }

    private fun url(
        mods: ModAudioProvider?,
        alternate: suspend () -> ResolvedDownloadSource? = { null },
        resolve: suspend () -> ResolvedDownloadSource?
    ) = runBlocking { resolvePlatformSongWithMods(song, "exhigh", mods, alternate, resolve)?.url }

    @Test
    fun platformStaysFirstUnlessTheUserPrefersTheMod() {
        assertEquals("https://platform", url(null) { platform })
        assertEquals("https://platform", url(Mods(after = "https://mod")) { platform })
        assertEquals("https://mod", url(Mods(before = "https://mod")) { error("must not ask the platform") })
    }

    @Test
    fun refusedSongsGoToTheModAndKeepTheReasonOtherwise() {
        val refuse: suspend () -> ResolvedDownloadSource? = { throw DownloadSourceUnavailableException("refused") }
        assertEquals("https://mod", url(Mods(after = "https://mod"), resolve = refuse))
        assertEquals("https://mod", url(Mods(after = "https://mod")) { null })
        assertNull(url(Mods()) { null })
        assertThrows(DownloadSourceUnavailableException::class.java) { url(Mods(), resolve = refuse) }
    }

    @Test
    fun theVideoIsTheLastResortAfterARefusal() {
        val video: suspend () -> ResolvedDownloadSource? = { ResolvedDownloadSource("https://video") }
        val unwanted: suspend () -> ResolvedDownloadSource? = { error("must not search for a video") }
        val refusal = DownloadSourceUnavailableException("preview", DownloadFailureReason.PREVIEW_ONLY)
        assertEquals("https://video", url(null, video) { throw refusal })
        assertEquals("https://video", url(Mods(), video) { throw refusal })
        assertEquals("https://mod", url(Mods(after = "https://mod"), unwanted) { throw refusal })
        assertEquals("https://platform", url(null, unwanted) { platform })
        assertNull("a failed request is tried again, not replaced", url(null, unwanted) { null })
        val kept = assertThrows(DownloadSourceUnavailableException::class.java) { url(null) { throw refusal } }
        assertEquals(DownloadFailureReason.PREVIEW_ONLY, kept.failureReason)
    }

    @Test
    fun wholeFilesAreDownloadedBeforePlaylists() {
        fun source(vararg files: String) = runBlocking {
            val stream = ModStream(
                "https://a/list.m3u8", candidateUrls = files.toList() + "https://b/list.m3u8", mimeType = null, quality = "exhigh",
                playlistUrls = setOf("https://a/list.m3u8", "https://b/list.m3u8"), sourceName = "m", cacheKey = "k", origin = "o"
            )
            checkNotNull(resolvePlatformSongWithMods(song, "exhigh", Mods(before = "x", answer = stream)) { null })
        }
        val file = source("https://a/1.flac", "https://a/2.flac")
        assertEquals("https://a/1.flac", file.url)
        assertEquals(listOf("https://a/2.flac"), file.candidateUrls)
        assertEquals(YouTubePlayableStreamType.DIRECT, file.streamType)

        val list = source()
        assertEquals("https://a/list.m3u8", list.url)
        assertEquals(listOf("https://b/list.m3u8"), list.candidateUrls)
        assertEquals("joined from its segments, not saved as text", YouTubePlayableStreamType.HLS, list.streamType)
        assertEquals("aac", list.fileExtensionHint)
    }

    private fun stream(change: ModStream.() -> ModStream = { this }) =
        ModStream("https://own", quality = "exhigh", sourceName = "m", cacheKey = "k", origin = "com.example.demo").change()

    @Test
    fun theModLearnsThatItIsADownloadAndWhatFailed() {
        val mods = Mods()
        val rejected = ModRejectedUrl("https://old", 410)
        runBlocking {
            resolveModSong(song, "exhigh", mods = mods)
            resolveModSong(song, "exhigh", ModQualityUse.Stream, rejected, mods)
            resolveModSong(song, "exhigh", mods = mods, chosen = "lossless")
        }
        assertEquals(
            listOf(
                "mod:master" to ModUrlRequest(ModUrlReason.Download), "exhigh" to ModUrlRequest(ModUrlReason.Download, rejected),
                "lossless" to ModUrlRequest(ModUrlReason.Download)
            ),
            mods.asked
        )
    }

    @Test
    fun aClipIsNotSavedAsTheSong() {
        val clip = Mods(before = "x", after = "x", answer = stream { copy(preview = ModPreview(), notice = "60 seconds only") })
        val refused = assertThrows(DownloadSourceUnavailableException::class.java) { runBlocking { resolveModSong(song, "exhigh", mods = clip) } }
        assertEquals(DownloadFailureReason.PREVIEW_ONLY to "60 seconds only", refused.failureReason to refused.userMessage)
        assertEquals("a clip never replaces the platform's file", "https://platform", url(clip) { platform })
        assertNull(url(clip) { null })
    }

    @Test
    fun aRefusalKeepsTheWordsOfTheMod() {
        val refusing = object : ModAudioProvider by Mods() {
            override suspend fun resolve(song: SongItem, quality: String, request: ModUrlRequest): ModStream =
                throw ModSongRefusedException("member", "Members only")
        }
        val refused = assertThrows(DownloadSourceUnavailableException::class.java) { runBlocking { resolveModSong(song, "exhigh", mods = refusing) } }
        assertEquals("Members only", refused.userMessage)
        assertEquals(DownloadFailureReason.SOURCE_UNAVAILABLE, refused.failureReason)
    }

    @Test
    fun whatTheModKnowsAboutTheFileIsChecked() {
        fun source(change: ModStream.() -> ModStream) = runBlocking { resolveModSong(song, "exhigh", mods = Mods(answer = stream(change))) }
        val known = source { copy(file = ModFileInfo("f1", 5_000, "ab")) }
        assertEquals(listOf(5_000L, "ab", "mod:com.example.demo:f1"), listOf(known.contentLength, known.contentMd5, known.contentId))
        assertEquals("mod:com.example.demo:ab", source { copy(file = ModFileInfo(md5 = "ab")) }.contentId)
        assertNull(source { this }.contentId)
        val list = source { copy(playlistUrls = setOf(url), file = ModFileInfo("f1", 900, "ab")) }
        assertNull("this describes the list, not the sound", list.contentLength)
        assertNull(list.contentId)
    }

    @Test
    fun songOfAMissingModFailsForGood() {
        val own = runBlocking { resolveModSong(song, "exhigh", mods = Mods()) }
        assertEquals("https://own", own.url)
        assertEquals(listOf("https://own/spare"), own.candidateUrls)
        assertThrows(DownloadSourceUnavailableException::class.java) {
            runBlocking { resolveModSong(song, "exhigh", mods = null) }
        }
    }
}
