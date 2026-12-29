package moe.ouom.neriplayer.core.player.metadata

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerEnvironment
import moe.ouom.neriplayer.core.player.host.PlayerListenTogetherAccess
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.data.local.storage.source.lyricsCacheDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class NeteaseLyricsRefreshTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val application = mock(Application::class.java)
    private val cache = object : PlayerLyricsProvider.NeteaseLyricsCacheStore {
        val values = mutableMapOf<Long, NeteaseLyricsCacheEntry>()
        override fun get(songId: Long) = values[songId]
        override fun put(songId: Long, entry: NeteaseLyricsCacheEntry) {
            values[songId] = entry
        }
    }
    private var previous: PlayerEnvironment? = null
    private var requests = 0

    @Before
    fun installEnvironment() {
        `when`(application.applicationContext).thenReturn(application)
        `when`(application.filesDir).thenReturn(folder.root)
        PlayerLyricsProvider.clearLyricsCaches()
        previous = PlayerDependencies.replaceForTest(
            PlayerEnvironment(
                application = application,
                repositories = mock(PlayerRepositoryDependencies::class.java),
                downloads = mock(PlayerDownloadAccess::class.java),
                listenTogether = mock(PlayerListenTogetherAccess::class.java),
                presentation = mock(PlayerPresentationHost::class.java),
                isReady = { true },
                launchBackgroundIo = { block -> CoroutineScope(Dispatchers.Unconfined).launch(block = block) }
            )
        )
    }

    @After
    fun restoreEnvironment() {
        PlayerDependencies.replaceForTest(previous)
        PlayerLyricsProvider.clearLyricsCaches()
    }

    @Test
    fun `reading original, translation and phonetics of a new song downloads its lyrics once`() = runTest {
        repeat(3) { read { reply("line") } }

        assertEquals(1, requests)
    }

    @Test
    fun `lyrics kept from an earlier day are compared with the server once and replaced`() = runTest {
        NeteaseLyricFiles().write(lyricsCacheDirectory(application), SONG, reply("old line"))

        assertEquals("the kept lyrics show at once", "old line", read { reply("new line") })
        assertEquals("new line", read { reply("new line") })
        assertEquals("new line", read { reply("new line") })

        assertEquals(1, requests)
    }

    @Test
    fun `a refused request does not count as a comparison`() = runTest {
        NeteaseLyricFiles().write(lyricsCacheDirectory(application), SONG, reply("old line"))

        read { """{"code":301,"msg":"login"}""" }
        read { reply("new line") }

        assertEquals(2, requests)
        assertEquals("new line", read { reply("new line") })
    }

    @Test
    fun `lyrics are compared again after a while and after clearing the cache`() {
        var now = 0L
        val checks = NeteaseLyricChecks { now }
        checks.record(SONG)

        now = NeteaseLyricChecks.RECENT_MS - 1
        assertTrue(checks.isRecent(SONG))
        now += 1
        assertFalse(checks.isRecent(SONG))

        checks.record(SONG)
        checks.clear()
        assertFalse(checks.isRecent(SONG))
    }

    private suspend fun read(answer: () -> String): String =
        PlayerLyricsProvider.getOrLoadNeteaseLyricsCacheEntry(SONG, cache) {
            requests += 1
            answer()
        }.preferredLyricEntries.single().text

    private fun reply(line: String) = """{"code":200,"lrc":{"lyric":"[00:01.00]$line"}}"""

    private companion object {
        const val SONG = 77_001L
    }
}
