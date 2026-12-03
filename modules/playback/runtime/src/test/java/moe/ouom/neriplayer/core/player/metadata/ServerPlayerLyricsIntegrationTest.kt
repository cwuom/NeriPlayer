package moe.ouom.neriplayer.core.player.metadata

import android.app.Application
import android.util.LruCache
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerEnvironment
import moe.ouom.neriplayer.core.player.host.PlayerListenTogetherAccess
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito
import org.mockito.stubbing.Answer

class ServerPlayerLyricsIntegrationTest {
    private val profile = SubsonicProfile("00000000-0000-0000-0000-000000000009", "Server", "https://server.test/", "user")
    private val ref = ServerSongRef(profile.id, "song")
    private val song = SongItem(ref.numericId, "Signal", "Artist", SongSourceTags.NETEASE, 0, 180_000, null,
        channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)
    private val application = Application()
    private var serverResult: List<LyricEntry> = emptyList()
    private var serverError: Exception? = null
    private var matchEmpty = false
    private var serverReads = 0
    private var matchReads = 0
    private var accountsLoaded = false
    private var matchedSource = EditableLyricMatchSource.CLOUD_MUSIC
    private var preferredReads = 0
    private var downloadedOriginal: String? = null
    private val downloads = Mockito.mock(PlayerDownloadAccess::class.java, Answer { call ->
        if (call.method.name == "getLyricContent") downloadedOriginal else Answers.RETURNS_DEFAULTS.answer(call)
    })
    private val neteaseIds = mutableListOf<Long>()
    private val netease = Mockito.mock(NeteaseClient::class.java, Answer { call ->
        if (call.method.name == "getLyricNew") {
            neteaseIds += call.getArgument<Long>(0)
            """{"romalrc":{"lyric":"[00:01.00]romaji"}}"""
        } else Answers.RETURNS_DEFAULTS.answer(call)
    })
    private val neteaseCache = mock<LruCache<Long, NeteaseLyricsCacheEntry>>()
    private val youtubeCache = mock<LruCache<String, YouTubeMusicLyricsCacheEntry>>()
    private val matcher = Mockito.mock(EditableLyricsMatcher::class.java, Answer { call ->
        when (call.method.name) {
            "matchLyrics" -> {
                matchReads++
                if (matchEmpty) emptyList() else listOf(candidate(matchedSource))
            }
            "matchHighConfidenceLyricsForSource" -> {
                preferredReads++
                listOf(candidate(call.getArgument(1)))
            }
            else -> Answers.RETURNS_DEFAULTS.answer(call)
        }
    })
    private lateinit var registry: Any
    private lateinit var environment: java.lang.reflect.Field
    private var previous: Any? = null

    @Before fun install() {
        registry = requireNotNull(PlayerDependencies::class.java.getDeclaredField("registry").apply { isAccessible = true }.get(null))
        environment = registry.javaClass.getDeclaredField("environment").apply { isAccessible = true }
        previous = environment.get(registry)
        environment.set(registry, null)
        val accounts = Mockito.mock(SubsonicAccounts::class.java, Answer { call ->
            when (call.method.name) {
                "load" -> { accountsLoaded = true; Unit }
                "profile" -> if (accountsLoaded) profile else null
                else -> Answers.RETURNS_DEFAULTS.answer(call)
            }
        })
        val server = Mockito.mock(SubsonicRepository::class.java, Answer { call ->
            when (call.method.name) {
                "getAccounts" -> accounts
                "lyrics" -> {
                    serverReads++
                    accountsLoaded = true
                    serverError?.let { throw it }
                    serverResult
                }
                else -> Answers.RETURNS_DEFAULTS.answer(call)
            }
        })
        val repositories = mock<PlayerRepositoryDependencies>()
        Mockito.`when`(repositories.subsonicRepository).thenReturn(server)
        PlayerDependencies.install(PlayerEnvironment(application, repositories, downloads,
            mock<PlayerListenTogetherAccess>(), mock<PlayerPresentationHost>(), { false }, { Job().apply { complete() } }))
        PlayerLyricsProvider.clearLyricsCaches()
    }

    @After fun restore() {
        PlayerLyricsProvider.clearLyricsCaches()
        environment.set(registry, previous)
    }

    @Test fun `public getters reuse one online result and use the matched netease id for romanization`() = runTest {
        assertEquals(listOf("original"), original().map { it.text })
        assertEquals(listOf("translation"), translated().map { it.text })
        assertEquals(listOf("romaji"), romanized().map { it.text })
        assertEquals(1, serverReads)
        assertEquals(1, matchReads)
        assertEquals(listOf(123L), neteaseIds)
    }

    @Test fun `server lyrics win and their missing companion tracks never trigger automatic matches`() = runTest {
        serverResult = listOf(LyricEntry("server", 1000, 2000))
        assertEquals(serverResult, original())
        assertEquals(emptyList<LyricEntry>(), translated())
        assertEquals(emptyList<LyricEntry>(), romanized())
        assertEquals(1, serverReads)
        assertEquals(0, matchReads)
        assertEquals(emptyList<Long>(), neteaseIds)
    }

    @Test fun `manual tracks and explicit clearing keep priority over a preferred source`() = runTest {
        for (text in listOf("[00:01.00]user", "")) {
            val edited = song.copy(lyricSyncEdited = true, matchedLyric = text,
                matchedTranslatedLyric = text, matchedRomanizedLyric = text)
            val expected = if (text.isEmpty()) emptyList() else listOf("user")
            assertEquals(expected, original(edited, LyricSourcePreference.Kugou).map { it.text })
            assertEquals(expected, translated(edited, LyricSourcePreference.Kugou).map { it.text })
            assertEquals(expected, romanized(edited, LyricSourcePreference.Kugou).map { it.text })
        }
        assertEquals(0, serverReads)
        assertEquals(0, matchReads)
        assertEquals(0, preferredReads)
    }

    @Test fun `stored original never gets an automatic online translation or romanization`() = runTest {
        for (stored in listOf("[00:01.00]user", "")) {
            val edited = song.copy(lyricSyncEdited = true, matchedLyric = stored)
            val expected = if (stored.isEmpty()) emptyList() else listOf("user")
            assertEquals(expected, original(edited).map { it.text })
            assertEquals(emptyList<LyricEntry>(), translated(edited))
            assertEquals(emptyList<LyricEntry>(), romanized(edited))
        }
        assertEquals(0, serverReads)
        assertEquals(0, matchReads)
        assertEquals(emptyList<Long>(), neteaseIds)
    }

    @Test fun `downloaded original never gets an automatic online translation or romanization`() = runTest {
        downloadedOriginal = "[00:01.00]downloaded"
        assertEquals(listOf("downloaded"), original().map { it.text })
        assertEquals(emptyList<LyricEntry>(), translated())
        assertEquals(emptyList<LyricEntry>(), romanized())
        assertEquals(0, serverReads)
        assertEquals(0, matchReads)
        assertEquals(emptyList<Long>(), neteaseIds)
    }

    @Test fun `a download finished after an online fallback hides the cached fallback source`() = runTest {
        matchedSource = EditableLyricMatchSource.KUGOU
        assertEquals(listOf("original"), original().map { it.text })
        assertEquals(LyricSourcePreference.Kugou, peekResolvedServerLyricSource(song, preferWordTimed = true))

        downloadedOriginal = "[00:01.00]downloaded"
        assertEquals(listOf("downloaded"), original().map { it.text })
        org.junit.Assert.assertNull(peekResolvedServerLyricSource(song, preferWordTimed = true))
    }

    @Test fun `a definite miss is shared by original translation and romanization`() = runTest {
        matchEmpty = true
        assertEquals(emptyList<LyricEntry>(), original())
        assertEquals(emptyList<LyricEntry>(), translated())
        assertEquals(emptyList<LyricEntry>(), romanized())
        assertEquals(1, serverReads)
        assertEquals(1, matchReads)
    }

    @Test fun `explicit source preference wins over available server lyrics`() = runTest {
        serverResult = listOf(LyricEntry("server", 1000, 2000))
        assertEquals(listOf("original"), original(preference = LyricSourcePreference.CloudMusic).map { it.text })
        assertEquals(0, serverReads)
        assertEquals(0, matchReads)
        assertEquals(1, preferredReads)
        assertEquals(listOf(123L), neteaseIds)
    }

    @Test fun `saved word timed ttml romanization bypasses server and online matching`() = runTest {
        val saved = song.copy(matchedLyric = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body><div><p begin="00:01.000" end="00:02.000">
                <span begin="00:01.000" end="00:01.500">Hello</span>
                <span begin="00:01.500" end="00:02.000">World</span>
                <span ttm:role="x-roman">Halo</span>
              </p></div></body>
            </tt>
        """.trimIndent())
        assertEquals(listOf("Halo"), romanized(saved).map { it.text })
        assertEquals(0, serverReads)
        assertEquals(0, matchReads)
    }

    @Test fun `server failure degrades optional companion tracks while original remains retryable`() = runTest {
        val failure = java.io.IOException("server outage")
        serverError = failure
        matchEmpty = true
        assertEquals(emptyList<LyricEntry>(), translated())
        assertEquals(emptyList<LyricEntry>(), romanized())
        try {
            original()
            org.junit.Assert.fail("original lookup must preserve retryable server failure")
        } catch (actual: java.io.IOException) {
            assertEquals(failure.message, actual.message)
        }
    }

    @Test fun `resolved server lyric source tracks fallback provider and clears for server lyrics`() = runTest {
        matchedSource = EditableLyricMatchSource.KUGOU
        assertEquals(listOf("original"), original().map { it.text })
        assertEquals(LyricSourcePreference.Kugou, peekResolvedServerLyricSource(song, preferWordTimed = true))

        val nativeRef = ServerSongRef(profile.id, "native")
        val nativeSong = song.copy(name = "Native Track", audioId = nativeRef.audioId, mediaUri = nativeRef.mediaUri)
        serverResult = listOf(LyricEntry("server", 1000, 2000))
        assertEquals(listOf("server"), original(nativeSong).map { it.text })
        org.junit.Assert.assertNull(peekResolvedServerLyricSource(nativeSong, preferWordTimed = true))

        org.junit.Assert.assertNull(peekResolvedServerLyricSource(song.copy(matchedLyric = "[00:01.00]edited"), preferWordTimed = true))
        org.junit.Assert.assertNull(peekResolvedServerLyricSource(song.copy(lyricSyncEdited = true, matchedLyric = ""), preferWordTimed = true))
        org.junit.Assert.assertNull(peekResolvedServerLyricSource(song.copy(originalLyric = "[00:01.00]legacy"), preferWordTimed = true))
        assertEquals(
            LyricSourcePreference.Kugou,
            peekResolvedServerLyricSource(
                song.copy(lyricSyncEdited = true, matchedTranslatedLyric = "[00:01.00]译文"),
                preferWordTimed = true
            )
        )
    }

    private suspend fun original(value: SongItem = song, preference: LyricSourcePreference = LyricSourcePreference.Automatic) =
        PlayerLyricsProvider.getLyrics(value, application, netease, neteaseCache, mock<YouTubeMusicClient>(),
            mock<LrcLibLyricsRepository>(), matcher, mock<AmllLyricsRepository>(), true, true, preference, youtubeCache, "bili",
            mock<BiliClient>(), BiliSubtitleLyricsOptions())

    private suspend fun translated(value: SongItem = song, preference: LyricSourcePreference = LyricSourcePreference.Automatic) =
        PlayerLyricsProvider.getTranslatedLyrics(value, application, netease, neteaseCache, matcher, true, preference, youtubeCache, "bili",
            mock<BiliClient>(), BiliSubtitleLyricsOptions())

    private suspend fun romanized(value: SongItem = song, preference: LyricSourcePreference = LyricSourcePreference.Automatic) =
        PlayerLyricsProvider.getRomanizedLyrics(value, application, netease, neteaseCache, matcher, true, preference)

    private fun candidate(source: EditableLyricMatchSource) = RankedEditableLyricMatch(
        EditableLyricMatchCandidate("123", source, "Signal", "Artist", durationMs = 180_000,
            lyrics = "[00:01.00]original", translatedLyrics = "[00:01.00]translation"),
        score = 120, durationDeltaMs = 0, confidence = EditableLyricMatchConfidence.HIGH)

    private inline fun <reified T : Any> mock(): T = Mockito.mock(T::class.java)
}
