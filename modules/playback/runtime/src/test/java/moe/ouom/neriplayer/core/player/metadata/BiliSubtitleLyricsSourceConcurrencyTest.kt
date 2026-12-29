package moe.ouom.neriplayer.core.player.metadata

import android.app.Application
import android.util.LruCache
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerEnvironment
import moe.ouom.neriplayer.core.player.host.PlayerListenTogetherAccess
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.amll.AmllTtmlLyrics
import moe.ouom.neriplayer.data.model.lyrics.amll.AmllTtmlSearchResult
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.lyrics.BiliSubtitleLyrics
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer

class BiliSubtitleLyricsSourceConcurrencyTest {
    @Before
    fun clearCachesBeforeTest() {
        PlayerLyricsProvider.clearLyricsCaches()
    }

    @After
    fun clearCachesAfterTest() {
        PlayerLyricsProvider.clearLyricsCaches()
    }

    @Test
    fun `another surfaces pending original lookup cannot hide published cc translations`() = runBlocking {
        val gate = PreferredLookupGate()
        val fixture = Fixture(gate)
        fixture.withDownloads {
            assertEquals(listOf("你好"), fixture.original(LyricSourcePreference.Automatic).map { it.text })
            val pendingOriginal = async { fixture.original(LyricSourcePreference.Kugou) }
            try {
                withTimeout(5_000L) { gate.entered.await() }

                // 外部输出已确定原文来源, 翻译读取不会再次尝试首选来源
                assertEquals(listOf("hello"), fixture.translated().map { it.text })
            } finally {
                gate.release.complete(Unit)
                assertEquals(listOf("你好"), withTimeout(5_000L) { pendingOriginal.await() }.map { it.text })
            }
            assertEquals(listOf("hello"), fixture.translated().map { it.text })
        }
    }

    @Test
    fun `downloaded original replacing cc clears its translation source`() = runBlocking {
        val fixture = Fixture()
        fixture.withDownloads {
            assertEquals(listOf("你好"), fixture.original(LyricSourcePreference.Automatic).map { it.text })
            assertTrue(fixture.isCcOriginal())
            fixture.downloadedOriginal = "[00:01.00]downloaded original"

            assertEquals(
                listOf("downloaded original"),
                fixture.original(LyricSourcePreference.Automatic).map { it.text }
            )

            assertFalse(fixture.isCcOriginal())
            assertTrue(fixture.translated().isEmpty())
        }
    }

    @Test
    fun `cancelled original lookup preserves the published cc translation source`() = runBlocking {
        val gate = PreferredLookupGate()
        val fixture = Fixture(gate)
        fixture.withDownloads {
            assertEquals(listOf("你好"), fixture.original(LyricSourcePreference.Automatic).map { it.text })
            val pendingOriginal = async { fixture.original(LyricSourcePreference.Kugou) }
            try {
                withTimeout(5_000L) { gate.entered.await() }
                withTimeout(5_000L) { pendingOriginal.cancelAndJoin() }

                assertTrue(fixture.isCcOriginal())
                assertEquals(listOf("hello"), fixture.translated().map { it.text })
            } finally {
                gate.release.complete(Unit)
                withTimeout(5_000L) { pendingOriginal.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `failed original lookup preserves the published cc translation source`() = runBlocking {
        val fixture = Fixture()
        fixture.withDownloads {
            assertEquals(listOf("你好"), fixture.original(LyricSourcePreference.Automatic).map { it.text })
            fixture.originalReadFailure = IOException("sidecar read failed")

            val failure = runCatching { fixture.original(LyricSourcePreference.Automatic) }.exceptionOrNull()

            assertTrue(failure is IOException)
            assertEquals("sidecar read failed", failure?.message)
            assertTrue(fixture.isCcOriginal())
            assertEquals(listOf("hello"), fixture.translated().map { it.text })
        }
    }

    @Test
    fun `cache clearing rejects an older cc load after a sidecar source is published`() = runBlocking {
        val gate = SubtitleLookupGate()
        val fixture = Fixture(subtitleGate = gate)
        fixture.withDownloads {
            val oldOriginal = async { fixture.original(LyricSourcePreference.Automatic) }
            try {
                withTimeout(5_000L) { gate.entered.await() }
                PlayerLyricsProvider.clearLyricsCaches()
                fixture.downloadedOriginal = "[00:01.00]downloaded original"
                assertEquals(
                    listOf("downloaded original"),
                    fixture.original(LyricSourcePreference.Automatic).map { it.text }
                )
                assertFalse(fixture.isCcOriginal())

                gate.release.complete(Unit)
                assertEquals(listOf("你好"), withTimeout(5_000L) { oldOriginal.await() }.map { it.text })
                val sourceAfterOldLoad = fixture.isCcOriginal()
                fixture.subtitleOriginal = "fresh CC original"
                val currentSubtitles = fixture.subtitles().lyrics

                assertEquals(
                    false to listOf("fresh CC original"),
                    sourceAfterOldLoad to currentSubtitles.map { it.text }
                )
            } finally {
                gate.release.complete(Unit)
                withTimeout(5_000L) { oldOriginal.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `failed cc load uses the subtitles another surface has published`() = loadTwiceAtOnce(
        beforeSecondAnswer = { trackList = { throw connectionReset } }
    ) { fixture, second ->
        assertEquals(listOf("你好"), second)
        assertTrue(fixture.isCcOriginal())
        assertEquals(listOf("hello"), fixture.translated().map { it.text })
    }

    @Test
    fun `subtitle files that cannot be read fall back to the published subtitles`() = loadTwiceAtOnce(
        beforeSecondAnswer = { originalCueFailure = connectionReset; translatedCueFailure = connectionReset }
    ) { fixture, second ->
        assertEquals(listOf("你好"), second)
        assertTrue(fixture.isCcOriginal())
        assertEquals(listOf("hello"), fixture.translated().map { it.text })
    }

    @Test
    fun `failed cc load keeps the source when the published subtitles are incomplete`() = loadTwiceAtOnce(
        beforeFirstAnswer = { translatedCueFailure = connectionReset },
        beforeSecondAnswer = { trackList = { throw connectionReset } }
    ) { fixture, second ->
        assertTrue(second.isEmpty())
        assertTrue(fixture.isCcOriginal())
    }

    @Test
    fun `failed cc load does not bring back subtitles that a download has replaced`() = loadTwiceAtOnce(
        beforeSecondAnswer = {
            trackList = { throw connectionReset }
            downloadedOriginal = "[00:01.00]downloaded original"
            assertEquals(listOf("downloaded original"), original(LyricSourcePreference.Automatic).map { it.text })
        }
    ) { fixture, second ->
        assertTrue(second.isEmpty())
        assertFalse(fixture.isCcOriginal())
    }

    @Test
    fun `reused subtitles do not take the source back from a download that arrived in between`() = runBlocking {
        val gate = SubtitleLookupGate()
        val fixture = Fixture(trackListGate = gate)
        fixture.withDownloads {
            val pending = async { fixture.subtitles() }
            withTimeout(5_000L) { gate.entered.await() }
            fixture.original(LyricSourcePreference.Automatic)
            fixture.trackList = { throw connectionReset }
            gate.release.complete(Unit)
            val reused = withTimeout(5_000L) { pending.await() }
            assertEquals(listOf("你好"), reused.lyrics.map { it.text })

            fixture.downloadedOriginal = "[00:01.00]downloaded original"
            fixture.original(LyricSourcePreference.Automatic)
            fixture.publish(reused)
            assertFalse(fixture.isCcOriginal())
        }
    }

    @Test
    fun `whole video that fails to load does not reuse a part that was read meanwhile`() = runBlocking {
        val fixture = Fixture()
        val wholeVideo = fixture.song.copy(album = SongSourceTags.BILIBILI, subAudioId = null)
        PlayerLyricsProvider.markBiliCcOriginal(wholeVideo, fromCc = true)
        var part = emptyList<String>()
        fixture.beforeVideoLookupFails = { part = runBlocking { fixture.subtitles() }.lyrics.map { it.text } }

        assertTrue(fixture.subtitles(wholeVideo).lyrics.isEmpty())
        assertEquals(listOf("你好"), part)
    }

    @Test
    fun `failed cc load clears the source once other lyrics replace it`() = runBlocking {
        val fixture = Fixture(amllEnabled = true)
        fixture.withDownloads {
            fixture.publishCcSource()
            fixture.trackList = { throw connectionReset }

            assertEquals(listOf("HelloWorld"), fixture.original(LyricSourcePreference.Automatic).map { it.text })
            assertFalse(fixture.isCcOriginal())
        }
    }

    @Test
    fun `video that has no subtitles any more clears the cc source`() = loadTwiceAtOnce(
        beforeSecondAnswer = { trackList = { JSONObject("""{"subtitles":[]}""") } }
    ) { fixture, second ->
        assertTrue(second.isEmpty())
        assertFalse(fixture.isCcOriginal())
        assertTrue(fixture.translated().isEmpty())
    }

    /** 两个界面同时读同一首歌的字幕：先读完的已经发布 CC 歌词，另一个这时才收到回应 */
    private fun loadTwiceAtOnce(
        beforeFirstAnswer: Fixture.() -> Unit = {},
        beforeSecondAnswer: suspend Fixture.() -> Unit,
        verify: suspend (fixture: Fixture, second: List<String>) -> Unit
    ) = runBlocking {
        val gate = SubtitleLookupGate()
        val loads = Fixture(trackListGate = gate)
        loads.withDownloads {
            val second = async { loads.original(LyricSourcePreference.Automatic) }
            try {
                withTimeout(5_000L) { gate.entered.await() }
                loads.beforeFirstAnswer()
                assertEquals(listOf("你好"), loads.original(LyricSourcePreference.Automatic).map { it.text })
                assertTrue(loads.isCcOriginal())

                loads.beforeSecondAnswer()
                gate.release.complete(Unit)
                verify(loads, withTimeout(5_000L) { second.await() }.map { it.text })
            } finally {
                gate.release.complete(Unit)
                withTimeout(5_000L) { second.cancelAndJoin() }
            }
        }
    }

    private class SubtitleLookupGate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        fun answer(invocation: InvocationOnMock, payload: () -> JSONObject): Any? {
            // Mockito 隐藏 suspend 参数, 该方法的 continuation 固定返回字幕 JSON
            @Suppress("UNCHECKED_CAST")
            val continuation = invocation.rawArguments.last() as Continuation<JSONObject>
            val lookup: suspend () -> JSONObject = {
                entered.complete(Unit)
                release.await()
                payload()
            }
            return lookup.startCoroutineUninterceptedOrReturn(continuation)
        }
    }

    private class PreferredLookupGate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val matcher: EditableLyricsMatcher = Mockito.mock(EditableLyricsMatcher::class.java, Answer { invocation ->
            if (invocation.method.name != "matchHighConfidenceLyricsForSource") {
                return@Answer Answers.RETURNS_DEFAULTS.answer(invocation)
            }
            // Mockito 隐藏 suspend 参数, 该方法的 continuation 固定返回匹配列表
            @Suppress("UNCHECKED_CAST")
            val continuation = invocation.rawArguments.last() as Continuation<List<RankedEditableLyricMatch>>
            val lookup: suspend () -> List<RankedEditableLyricMatch> = {
                entered.complete(Unit)
                release.await()
                emptyList()
            }
            lookup.startCoroutineUninterceptedOrReturn(continuation)
        })
    }

    private class Fixture(
        private val gate: PreferredLookupGate = PreferredLookupGate(),
        private val subtitleGate: SubtitleLookupGate? = null,
        private val trackListGate: SubtitleLookupGate? = null,
        private val amllEnabled: Boolean = false
    ) {
        var downloadedOriginal: String? = null
        var originalReadFailure: IOException? = null
        var subtitleOriginal = "你好"
        var trackList: () -> JSONObject = { JSONObject(TWO_TRACKS) }
        var originalCueFailure: IOException? = null
        var translatedCueFailure: IOException? = null
        var beforeVideoLookupFails: () -> Unit = {}
        private val subtitleGateUsed = AtomicBoolean()
        private val trackListGateUsed = AtomicBoolean()
        private val application = Mockito.mock(Application::class.java)
        private val downloads = Mockito.mock(PlayerDownloadAccess::class.java, Answer { invocation ->
            if (invocation.method.name != "getLyricContent") {
                return@Answer Answers.RETURNS_DEFAULTS.answer(invocation)
            }
            originalReadFailure?.let { throw it }
            downloadedOriginal
        })
        private val netease = Mockito.mock(NeteaseClient::class.java)
        private val neteaseCache = mock<LruCache<Long, NeteaseLyricsCacheEntry>>()
        private val youtube = Mockito.mock(YouTubeMusicClient::class.java)
        private val youtubeCache = mock<LruCache<String, YouTubeMusicLyricsCacheEntry>>()
        private val lrcLib = Mockito.mock(LrcLibLyricsRepository::class.java)
        private val amll = Mockito.mock(AmllLyricsRepository::class.java, Answer { invocation ->
            when (invocation.method.name) {
                "searchLyrics" -> listOf(AMLL_RESULT)
                "getLyrics" -> AmllTtmlLyrics(AMLL_TTML, AMLL_RESULT.file, "Signal", listOf("UP"), "Album")
                else -> Answers.RETURNS_DEFAULTS.answer(invocation)
            }
        })
        val song = SongItem(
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
        private val biliClient = Mockito.mock(BiliClient::class.java, Answer { invocation ->
            when (invocation.method.name) {
                "hasLoginSession" -> true
                "getVideoBasicInfoByAvid" -> {
                    beforeVideoLookupFails()
                    throw connectionReset
                }
                "getPlayerSubtitlePayload" ->
                    if (trackListGate != null && trackListGateUsed.compareAndSet(false, true)) {
                        trackListGate.answer(invocation) { trackList() }
                    } else trackList()
                "getSubtitlePayload" -> {
                    val isPrimary = invocation.getArgument<String>(0).endsWith("/zh.json")
                    (if (isPrimary) originalCueFailure else translatedCueFailure)?.let { throw it }
                    val text = if (isPrimary) subtitleOriginal else "hello"
                    val payload = JSONObject("""{"body":[{"from":1.0,"to":4.0,"content":"$text"}]}""")
                    if (isPrimary && subtitleGate != null && subtitleGateUsed.compareAndSet(false, true)) {
                        subtitleGate.answer(invocation) { payload }
                    } else payload
                }
                else -> Answers.RETURNS_DEFAULTS.answer(invocation)
            }
        })

        suspend fun original(preference: LyricSourcePreference): List<LyricEntry> = PlayerLyricsProvider.getLyrics(
            song, application, netease, neteaseCache, youtube, lrcLib, gate.matcher, amll,
            amllLyricsEnabled = amllEnabled,
            preferWordTimedLyrics = amllEnabled,
            defaultLyricSource = preference,
            ytMusicLyricsCache = youtubeCache,
            biliSourceTag = SongSourceTags.BILIBILI,
            biliClient = biliClient,
            biliSubtitleOptions = BiliSubtitleLyricsOptions()
        )

        suspend fun translated(): List<LyricEntry> = PlayerLyricsProvider.getTranslatedLyrics(
            song, application, netease, neteaseCache, gate.matcher,
            preferWordTimedLyrics = false,
            defaultLyricSource = LyricSourcePreference.Automatic,
            ytMusicLyricsCache = youtubeCache,
            biliSourceTag = SongSourceTags.BILIBILI,
            biliClient = biliClient,
            biliSubtitleOptions = BiliSubtitleLyricsOptions()
        )

        fun publishCcSource() = PlayerLyricsProvider.markBiliCcOriginal(song, fromCc = true)

        fun isCcOriginal(): Boolean = PlayerLyricsProvider.isBiliCcOriginal(song)

        suspend fun subtitles(of: SongItem = song): BiliSubtitleLyrics = PlayerLyricsProvider.loadBiliSubtitleLyrics(
            song = of,
            biliClient = biliClient
        )

        fun publish(subtitles: BiliSubtitleLyrics) = PlayerLyricsProvider.publishBiliOriginalSource(
            song, PlayerLyricsProvider.currentLyricsCacheGeneration(), subtitles, subtitles.lyrics
        )

        suspend fun withDownloads(block: suspend () -> Unit) {
            val previous = PlayerDependencies.replaceForTest(null)
            try {
                PlayerDependencies.install(
                    PlayerEnvironment(
                        application,
                        Mockito.mock(PlayerRepositoryDependencies::class.java),
                        downloads,
                        Mockito.mock(PlayerListenTogetherAccess::class.java),
                        Mockito.mock(PlayerPresentationHost::class.java),
                        { false },
                        { Job().apply { complete() } }
                    )
                )
                block()
            } finally {
                PlayerDependencies.replaceForTest(previous)
            }
        }

        private inline fun <reified T : Any> mock(): T = Mockito.mock(T::class.java)
    }

    private companion object {
        val connectionReset = IOException("connection reset")
        const val TWO_TRACKS = """{"subtitles":[
            {"id":1,"lan":"zh-CN","lan_doc":"中文","type":0,"subtitle_url":"https://i0.hdslb.com/zh.json"},
            {"id":2,"lan":"en-US","lan_doc":"English","type":0,"subtitle_url":"https://i0.hdslb.com/en.json"}
        ]}"""
        // 结尾要接近歌曲时长，否则会被当成另一首歌
        const val AMLL_TTML = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div>
            <p begin="00:01.000" end="04:00.000">
                <span begin="00:01.000" end="00:02.000">Hello</span>
                <span begin="00:02.000" end="04:00.000">World</span>
            </p></div></body></tt>"""
        val AMLL_RESULT = AmllTtmlSearchResult(
            file = "signal.ttml", title = "Signal", titles = listOf("Signal"),
            artist = "UP", artists = listOf("UP"), albums = listOf("Album"),
            ncmIds = emptyList(), qqIds = emptyList(), score = 120
        )
    }
}
