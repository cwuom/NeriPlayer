package moe.ouom.neriplayer.core.player.metadata

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.resolveBiliSong
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito
import org.mockito.stubbing.Answer

class BiliSubtitleLyricsPartCacheTest {
    private val requests = mutableListOf<String>()
    private var whileLoadingTracks: () -> Unit = {}
    private val client = fakeClient()

    @Before
    fun clearCachesBeforeTest() {
        PlayerLyricsProvider.clearLyricsCaches()
    }

    @After
    fun clearCachesAfterTest() {
        PlayerLyricsProvider.clearLyricsCaches()
    }

    @Test
    fun `whole video keeps the subtitles of its own part after another part was played`() = runTest {
        assertEquals("subtitles of 102", shownFor(partSong(cid = 102L)))

        assertEquals("subtitles of 101", shownFor(wholeVideo()))
        assertEquals(playedPart(wholeVideo()), shownFor(wholeVideo()))
    }

    @Test
    fun `part stored only in the album does not decide the part of the whole video`() = runTest {
        val albumPart = partSong(cid = 103L).copy(subAudioId = null)
        assertEquals("subtitles of 103", shownFor(albumPart))

        assertEquals("subtitles of 101", shownFor(wholeVideo()))
    }

    @Test
    fun `videos saved without a part follow the page their own name selects`() = runTest {
        val namedLikePart = wholeVideo().copy(name = "Chorus")

        assertEquals("subtitles of 102", shownFor(namedLikePart))
        assertEquals("subtitles of 101", shownFor(wholeVideo()))
        assertEquals("subtitles of 102", shownFor(namedLikePart))
        assertEquals(playedPart(namedLikePart), shownFor(namedLikePart))
    }

    @Test
    fun `old encoded id does not reuse the part of the video with the same number`() = runTest {
        val direct = wholeVideo()
        val oldEncoded = direct.copy(audioId = null)

        assertEquals("subtitles of 101", shownFor(direct))
        assertEquals("subtitles of 901", shownFor(oldEncoded))
        assertEquals("subtitles of 101", shownFor(direct))
        assertEquals(playedPart(oldEncoded), shownFor(oldEncoded))
    }

    @Test
    fun `repeated plays send no further requests`() = runTest {
        shownFor(partSong(cid = 102L))
        shownFor(wholeVideo())
        requests.clear()

        assertEquals("subtitles of 101", shownFor(wholeVideo()))
        assertEquals("subtitles of 102", shownFor(partSong(cid = 102L)))
        assertEquals("subtitles of 101", shownFor(wholeVideo()))
        // 本地文件的 id 是另外算的，仍是同一个视频
        assertEquals("subtitles of 101", shownFor(wholeVideo().copy(id = 5L)))

        assertEquals(emptyList<String>(), requests)
    }

    @Test
    fun `name a mod shows during playback keeps the part and sends no requests`() = runTest {
        val song = wholeVideo()
        val shown = SongLabels.remember(song, song.copy(name = "Chorus", artist = "Corrected"))
        shownFor(song)
        requests.clear()

        assertEquals("subtitles of 101", shownFor(shown))

        assertEquals(emptyList<String>(), requests)
    }

    @Test
    fun `name a mod shows does not take over the part of a song saved under that name`() = runTest {
        val song = wholeVideo()
        val savedUnderName = song.copy(name = "Chorus", artist = "Saved")
        val shown = SongLabels.remember(song, song.copy(name = "Chorus", artist = "Corrected"))

        assertEquals("subtitles of 102", shownFor(savedUnderName))
        assertEquals("subtitles of 101", shownFor(shown))
        assertEquals("subtitles of 102", shownFor(savedUnderName))
    }

    @Test
    fun `other subtitle language chosen after a mod changed the name belongs to the same part`() = runTest {
        val song = wholeVideo()
        val shown = SongLabels.remember(song, song.copy(name = "Chorus", artist = "Corrected"))
        shownFor(song)

        assertEquals("subtitles of 101", shownFor(shown, language = "en-US"))
        assertEquals("subtitles of 101", shownFor(song, language = "en-US"))
    }

    @Test
    fun `subtitles first loaded after a mod tidied the name follow the part that is playing`() = runTest {
        val song = wholeVideo().copy(name = "Chorus")
        val shown = SongLabels.remember(song, song.copy(name = "Chorus (Live)", artist = "Corrected"))

        assertEquals(playedPart(song), shownFor(shown))
    }

    @Test
    fun `name a mod gives another song during the request does not receive the part found`() = runTest {
        val song = wholeVideo().copy(artist = "Same uploader")
        val savedUnderName = song.copy(name = "Chorus")
        whileLoadingTracks = { SongLabels.remember(song, savedUnderName) }

        assertEquals("subtitles of 102", shownFor(savedUnderName))
        assertEquals("subtitles of 101", shownFor(song))
    }

    @Test
    fun `subtitle choices of a song renamed by a mod belong to the part that is playing`() = runTest {
        val song = wholeVideo()
        val shown = SongLabels.remember(song, song.copy(name = "Chorus", artist = "Corrected"))

        PlayerLyricsProvider.loadBiliSubtitleTracks(shown, client)

        assertEquals(listOf("tracks 101"), requests.filter { it.startsWith("tracks") })
    }

    @Test
    fun `song that names its part never looks up the video`() = runTest {
        shownFor(partSong(cid = 102L))

        assertEquals(listOf("tracks 102", "cues 102"), requests)
    }

    private suspend fun shownFor(song: SongItem, language: String = ""): String =
        PlayerLyricsProvider.loadBiliSubtitleLyrics(
            song = song,
            biliClient = client,
            options = BiliSubtitleLyricsOptions(preferredLanguage = language)
        ).lyrics.single().text

    /** 音频解析为这首歌选中的分 P */
    private suspend fun playedPart(song: SongItem): String = "subtitles of ${resolveBiliSong(song, client)?.cid}"

    private fun wholeVideo(): SongItem = SongItem(
        id = VIDEO,
        name = "Whole concert",
        artist = "UP",
        album = "Bilibili",
        albumId = 0L,
        durationMs = 600_000L,
        coverUrl = null,
        channelId = "bilibili",
        audioId = VIDEO.toString()
    )

    private fun partSong(cid: Long): SongItem = wholeVideo().copy(
        name = "Part $cid",
        album = "Bilibili|$cid|BV1part",
        subAudioId = cid.toString()
    )

    private fun fakeClient(): BiliClient = Mockito.mock(BiliClient::class.java, Answer { invocation ->
        when (invocation.method.name) {
            "hasLoginSession" -> true
            "getVideoBasicInfoByAvid" -> {
                val avid = invocation.getArgument<Long>(0)
                requests += "video $avid"
                checkNotNull(videos[avid]) { "no such video: $avid" }
            }
            "getPlayerSubtitlePayload" -> {
                val cid = invocation.getArgument<Long>(1)
                requests += "tracks $cid"
                whileLoadingTracks()
                JSONObject(
                    """{"subtitles":[{"id":1,"lan":"en-US","lan_doc":"English","type":0,
                        "subtitle_url":"https://example.invalid/$cid"}]}"""
                )
            }
            "getSubtitlePayload" -> {
                val cid = invocation.getArgument<String>(0).substringAfterLast('/')
                requests += "cues $cid"
                JSONObject("""{"body":[{"from":1.0,"to":4.0,"content":"subtitles of $cid"}]}""")
            }
            else -> Answers.RETURNS_DEFAULTS.answer(invocation)
        }
    })

    private companion object {
        const val VIDEO = 170001L

        val videos = mapOf(
            VIDEO to video(VIDEO, "Whole concert", listOf(101L to "Opening", 102L to "Chorus", 103L to "Ending")),
            // 旧版把 av17 的第 1 P 存成 170001
            17L to video(17L, "Older video", listOf(901L to "Whole concert"))
        )

        fun video(avid: Long, title: String, parts: List<Pair<Long, String>>) = VideoBasicInfo(
            aid = avid,
            bvid = "BV$avid",
            title = title,
            coverUrl = "",
            desc = "",
            durationSec = 600,
            ownerMid = 1L,
            ownerName = "UP",
            ownerFace = "",
            stats = VideoStats(0L, 0L, 0L, 0L, 0L, 0L, 0L),
            pages = parts.mapIndexed { index, (cid, part) ->
                VideoPage(cid = cid, page = index + 1, part = part, durationSec = 200, width = 0, height = 0)
            }
        )
    }
}
