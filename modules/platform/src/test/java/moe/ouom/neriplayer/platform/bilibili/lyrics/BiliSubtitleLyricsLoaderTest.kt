package moe.ouom.neriplayer.platform.bilibili.lyrics

import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.subtitle.BiliSubtitleCue
import moe.ouom.neriplayer.data.model.bilibili.subtitle.BiliSubtitleTrack
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito
import org.mockito.stubbing.Answer

class BiliSubtitleLyricsLoaderTest {
    @Before
    fun clearTrackCache() {
        BiliSubtitleLyricsLoader.clearCachedTracks()
    }

    @Test
    fun `anonymous session reads no subtitle tracks`() = runTest {
        val calls = mutableListOf<String>()
        val client = fakeClient(login = false, calls = calls)

        val lyrics = BiliSubtitleLyricsLoader.load(biliSong(), client)

        assertTrue(lyrics.lyrics.isEmpty())
        assertEquals(listOf("hasLoginSession"), calls)
    }

    @Test
    fun `primary track becomes lyrics and the other language becomes translation`() = runTest {
        val zh = track("zh-CN", ZH_URL)
        val en = track("en-US", EN_URL)
        val client = fakeClient(
            login = true,
            tracks = listOf(zh, en),
            cues = mapOf(
                ZH_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "你好")),
                EN_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "hello"))
            )
        )

        val lyrics = BiliSubtitleLyricsLoader.load(biliSong(), client)

        assertEquals(listOf("你好"), lyrics.lyrics.map { it.text })
        assertEquals(listOf("hello"), lyrics.translatedLyrics.map { it.text })
        assertEquals("zh-CN", lyrics.track?.lan)
        assertEquals("en-US", lyrics.translatedTrack?.lan)
        assertEquals(101L, lyrics.cid)
    }

    @Test
    fun `single language subtitles keep no translation track`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("zh-CN", ZH_URL)),
            cues = mapOf(ZH_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "你好")))
        )

        val lyrics = BiliSubtitleLyricsLoader.load(biliSong(), client)

        assertEquals(listOf("你好"), lyrics.lyrics.map { it.text })
        assertTrue(lyrics.translatedLyrics.isEmpty())
        assertNull(lyrics.translatedTrack)
    }

    @Test
    fun `preferred language selects the requested track`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("zh-CN", ZH_URL), track("en-US", EN_URL)),
            cues = mapOf(
                ZH_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "你好")),
                EN_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "hello"))
            )
        )

        val lyrics = BiliSubtitleLyricsLoader.load(
            biliSong(),
            client,
            preferredLanguage = "en-US"
        )

        assertEquals(listOf("hello"), lyrics.lyrics.map { it.text })
        assertEquals("en-US", lyrics.track?.lan)
    }

    @Test
    fun `preferred language falls back to the automatic selection`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("zh-CN", ZH_URL)),
            cues = mapOf(ZH_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "你好")))
        )

        val lyrics = BiliSubtitleLyricsLoader.load(
            biliSong(),
            client,
            preferredLanguage = "ja"
        )

        assertEquals(listOf("你好"), lyrics.lyrics.map { it.text })
        assertEquals("zh-CN", lyrics.track?.lan)
    }

    @Test
    fun `video without subtitles yields an empty result`() = runTest {
        val client = fakeClient(login = true, tracks = emptyList())

        val lyrics = BiliSubtitleLyricsLoader.load(biliSong(), client)

        assertTrue(lyrics.lyrics.isEmpty())
        assertEquals(101L, lyrics.cid)
    }

    @Test
    fun `ai subtitles stay unusable when they are the only track and ai is disabled`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("ai-zh", AI_URL, isAi = true)),
            cues = mapOf(AI_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "自动字幕")))
        )

        val disabled = BiliSubtitleLyricsLoader.load(
            biliSong(),
            client,
            aiSubtitleAllowed = false
        )
        assertTrue(disabled.lyrics.isEmpty())

        val enabled = BiliSubtitleLyricsLoader.load(
            biliSong(),
            client,
            aiSubtitleAllowed = true
        )
        assertEquals(listOf("自动字幕"), enabled.lyrics.map { it.text })
        assertEquals("ai-zh", enabled.track?.lan)
    }

    @Test
    fun `only a complete track list without usable subtitles confirms that there are none`() = runTest {
        val ai = track("ai-zh", AI_URL, isAi = true)

        assertTrue(confirmsAbsence(fakeClient(login = true)))
        assertTrue(confirmsAbsence(fakeClient(login = true, tracks = listOf(ai)), aiSubtitleAllowed = false))

        // 未登录、字幕文件读不出内容、列表缺地址，都说明不了视频没有字幕
        assertFalse(confirmsAbsence(fakeClient(login = false)))
        assertFalse(confirmsAbsence(fakeClient(login = true, tracks = listOf(ai))))
        val withoutAddress = listOf(ai, track("zh-CN", url = ""))
        assertFalse(confirmsAbsence(fakeClient(login = true, tracks = withoutAddress), aiSubtitleAllowed = false))
    }

    @Test
    fun `answers without a readable track list confirm nothing`() = runTest {
        for (answer in listOf("{}", """{"subtitles":null}""", """{"subtitles":{}}""")) {
            assertFalse(answer, confirmsAbsence(fakeClient(login = true, trackList = { JSONObject(answer) })))
        }
        assertTrue(confirmsAbsence(fakeClient(login = true, trackList = { JSONObject("""{"subtitles":[]}""") })))
    }

    @Test
    fun `empty track list confirms nothing while an old encoded id is unresolved`() = runTest {
        val oldEncoded = biliSong().copy(audioId = null)

        assertFalse(confirmsAbsence(fakeClient(login = true), song = oldEncoded))
    }

    private suspend fun confirmsAbsence(
        client: BiliClient,
        song: SongItem = biliSong(),
        aiSubtitleAllowed: Boolean = true
    ): Boolean {
        BiliSubtitleLyricsLoader.clearCachedTracks()
        val attempt = LyricLoadFailure.attempt { BiliSubtitleLyricsLoader.load(song, client, aiSubtitleAllowed = aiSubtitleAllowed) }
        val result = attempt.result
        assertTrue(result.lyrics.isEmpty())
        // 没登录时没有去读，不算出错
        assertEquals("whoever wants the lyrics can tell", client.hasLoginSession() && !result.confirmedAbsent, attempt.hasFailed)
        return result.confirmedAbsent
    }

    @Test
    fun `a video or a subtitle file that cannot be reached is reported`() = runTest {
        val withoutPart = biliSong().copy(album = "Bilibili", subAudioId = null)
        assertTrue(LyricLoadFailure.attempt { BiliSubtitleLyricsLoader.load(withoutPart, fakeClient(login = true)) }.hasFailed)

        BiliSubtitleLyricsLoader.clearCachedTracks()
        val client = fakeClient(login = true, tracks = listOf(track("zh-CN", ZH_URL)), unreachable = true)
        val attempt = LyricLoadFailure.attempt { BiliSubtitleLyricsLoader.load(biliSong(), client) }
        assertTrue(attempt.result.lyrics.isEmpty() && attempt.hasFailed)
    }

    @Test
    fun `unreadable preferred track falls back to another track`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("en-US", EN_URL), track("zh-CN", ZH_URL)),
            cues = mapOf(ZH_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "你好")))
        )

        val lyrics = BiliSubtitleLyricsLoader.load(
            biliSong(),
            client,
            preferredLanguage = "en-US"
        )

        assertEquals("zh-CN", lyrics.track?.lan)
        assertEquals(listOf("你好"), lyrics.lyrics.map { it.text })
    }

    @Test
    fun `ai translation track is ignored when ai subtitles are disabled`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("zh-CN", ZH_URL), track("en-US", EN_URL, isAi = true)),
            cues = mapOf(
                ZH_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "你好")),
                EN_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "hello"))
            )
        )

        val lyrics = BiliSubtitleLyricsLoader.load(
            biliSong(),
            client,
            aiSubtitleAllowed = false
        )

        assertEquals(listOf("你好"), lyrics.lyrics.map { it.text })
        assertTrue(lyrics.translatedLyrics.isEmpty())
        assertNull(lyrics.translatedTrack)
    }

    @Test
    fun `automatic fallback to a later track is not treated as the preferred result`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("zh-CN", ZH_URL), track("en-US", EN_URL)),
            cues = mapOf(EN_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "hello")))
        )

        val lyrics = BiliSubtitleLyricsLoader.load(biliSong(), client)

        assertEquals(listOf("hello"), lyrics.lyrics.map { it.text })
        assertFalse(lyrics.preferredTrackMatched)
    }

    @Test
    fun `missing translation cues mark the result incomplete`() = runTest {
        val client = fakeClient(
            login = true,
            tracks = listOf(track("zh-CN", ZH_URL), track("en-US", EN_URL)),
            cues = mapOf(
                ZH_URL to listOf(BiliSubtitleCue(1_000L, 2_000L, "你好")),
                EN_URL to emptyList()
            )
        )

        val lyrics = BiliSubtitleLyricsLoader.load(biliSong(), client)

        assertEquals(listOf("你好"), lyrics.lyrics.map { it.text })
        assertTrue(lyrics.translatedLyrics.isEmpty())
        assertFalse(lyrics.translationComplete)
    }

    @Test
    fun `clearing tracks rejects an older metadata lookup from the cache`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val oldTracks = listOf(track("zh-CN", ZH_URL))
        val freshTracks = listOf(track("en-US", EN_URL))
        var metadataRequests = 0
        val client = Mockito.mock(BiliClient::class.java, Answer { invocation ->
            when (invocation.method.name) {
                "hasLoginSession" -> true
                "getPlayerSubtitlePayload" -> {
                    metadataRequests++
                    if (metadataRequests == 1) {
                        // 挂起第一份旧元数据, 确保清理发生在响应返回之前
                        @Suppress("UNCHECKED_CAST")
                        val continuation = invocation.rawArguments.last() as Continuation<JSONObject>
                        val lookup: suspend () -> JSONObject = {
                            entered.complete(Unit)
                            release.await()
                            subtitleTracksPayload(oldTracks)
                        }
                        lookup.startCoroutineUninterceptedOrReturn(continuation)
                    } else {
                        subtitleTracksPayload(freshTracks)
                    }
                }
                else -> Answers.RETURNS_DEFAULTS.answer(invocation)
            }
        })
        val oldLookup = async { BiliSubtitleLyricsLoader.loadTracks(biliSong(), client) }
        try {
            withTimeout(5_000L) { entered.await() }
            BiliSubtitleLyricsLoader.clearCachedTracks()
            release.complete(Unit)
            val oldResult = withTimeout(5_000L) { oldLookup.await() }
            assertEquals(listOf("zh-CN" to ZH_URL), oldResult.tracks.map { it.lan to it.url })

            val currentResult = BiliSubtitleLyricsLoader.loadTracks(biliSong(), client)

            assertEquals(listOf("en-US" to EN_URL), currentResult.tracks.map { it.lan to it.url })
            assertEquals(2, metadataRequests)
        } finally {
            release.complete(Unit)
            withTimeout(5_000L) { oldLookup.cancelAndJoin() }
            BiliSubtitleLyricsLoader.clearCachedTracks()
        }
    }

    private fun fakeClient(
        login: Boolean,
        tracks: List<BiliSubtitleTrack> = emptyList(),
        cues: Map<String, List<BiliSubtitleCue>> = emptyMap(),
        calls: MutableList<String> = mutableListOf(),
        unreachable: Boolean = false,
        trackList: () -> JSONObject = { subtitleTracksPayload(tracks) }
    ): BiliClient = Mockito.mock(BiliClient::class.java, Answer { invocation ->
        val name = invocation.method.name
        calls += name
        when (name) {
            "hasLoginSession" -> login
            "getPlayerSubtitlePayload" -> trackList()
            "getSubtitlePayload" -> if (unreachable) throw IOException("subtitle unavailable") else subtitleCuesPayload(
                cues[invocation.getArgument<String>(0)].orEmpty()
            )
            "getVideoBasicInfoByBvid", "getVideoBasicInfoByAvid" -> throw IOException("video lookup failed")
            else -> Answers.RETURNS_DEFAULTS.answer(invocation)
        }
    })

    private fun biliSong(): SongItem = SongItem(
        id = 170001L,
        name = "Signal",
        artist = "UP",
        album = "Bilibili|101|BV17x411w7KC",
        albumId = 0L,
        durationMs = 240_000L,
        coverUrl = null,
        channelId = "bilibili",
        audioId = "170001",
        subAudioId = "101"
    )

    private fun subtitleTracksPayload(tracks: List<BiliSubtitleTrack>): JSONObject {
        val items = JSONArray()
        tracks.forEach { track ->
            items.put(
                JSONObject()
                    .put("id", track.id)
                    .put("lan", track.lan)
                    .put("lan_doc", track.lanDoc)
                    .put("subtitle_url", track.url)
                    .put("type", if (track.isAiGenerated) 1 else 0)
            )
        }
        return JSONObject().put("subtitles", items)
    }

    private fun subtitleCuesPayload(cues: List<BiliSubtitleCue>): JSONObject {
        val items = JSONArray()
        cues.forEach { cue ->
            items.put(
                JSONObject()
                    .put("from", cue.startTimeMs / 1000.0)
                    .put("to", cue.endTimeMs / 1000.0)
                    .put("content", cue.content)
            )
        }
        return JSONObject().put("body", items)
    }

    private fun track(lan: String, url: String, isAi: Boolean = false): BiliSubtitleTrack =
        BiliSubtitleTrack(
            id = lan.hashCode().toLong(),
            lan = lan,
            lanDoc = lan,
            url = url,
            isAiGenerated = isAi
        )

    private companion object {
        const val ZH_URL = "https://example.invalid/zh.json"
        const val EN_URL = "https://example.invalid/en.json"
        const val AI_URL = "https://example.invalid/ai-zh.json"
    }
}
