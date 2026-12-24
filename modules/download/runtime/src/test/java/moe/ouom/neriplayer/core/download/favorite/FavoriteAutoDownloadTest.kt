package moe.ouom.neriplayer.core.download.favorite

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.favorite.FavoriteAutoDownload.Companion.ADDITION_DEBOUNCE
import moe.ouom.neriplayer.core.download.favorite.FavoriteAutoDownload.Companion.RETRY_DELAY
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteAutoDownloadTest {
    private val enabled = MutableStateFlow(true)
    private val ready = MutableStateFlow(true)
    private val playlists = MutableStateFlow(favorites(1L, 2L))
    private val downloads = mutableListOf<List<Long>>()
    private val pending = object : PendingFavoriteKeys {
        var keys = emptySet<String>()

        override fun read() = keys

        override fun update(change: (Set<String>) -> Set<String>) {
            keys = change(keys)
        }
    }

    private fun TestScope.startAutoDownload(
        hasLocalCopy: (SongItem) -> Boolean = { false },
        download: suspend (List<SongItem>) -> Boolean = { songs -> downloads.add(songs.map { it.id }) }
    ) {
        FavoriteAutoDownload(
            scope = backgroundScope,
            enabled = enabled,
            favorites = loadedFavoriteSongs(ready, playlists),
            pending = pending,
            withoutLocalCopies = { songs -> songs.filterNot(hasLocalCopy) },
            download = download
        ).start()
        settle()
    }

    private fun TestScope.settle() {
        runCurrent()
        advanceTimeBy(ADDITION_DEBOUNCE + 100.milliseconds)
    }

    @Test
    fun `a radio station cannot be saved to a file`() {
        val station = ServerRadioRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "one").toSong("Night", "radio.test", null)
        assertEquals(emptyList<SongItem>(), listOf(station).notDownloaded())
    }

    @Test
    fun `songs already imported from a folder are not downloaded again`() = runTest {
        startAutoDownload(hasLocalCopy = { it.id == 3L })

        playlists.value = favorites(3L, 1L, 2L)
        settle()
        assertEquals(emptyList<List<Long>>(), downloads)
        assertEquals(emptySet<String>(), pending.keys)

        playlists.value = favorites(4L, 3L, 1L, 2L)
        settle()
        assertEquals(listOf(listOf(4L)), downloads)
    }

    @Test
    fun `only songs added while the setting is on are downloaded`() = runTest {
        startAutoDownload()
        assertEquals(emptyList<List<Long>>(), downloads)

        playlists.value = favorites(3L, 1L, 2L)
        settle()

        assertEquals(listOf(listOf(3L)), downloads)
    }

    @Test
    fun `a song added right after start is not taken for an existing one`() = runTest {
        FavoriteAutoDownload(
            scope = backgroundScope,
            enabled = enabled,
            favorites = loadedFavoriteSongs(ready, playlists),
            pending = pending,
            withoutLocalCopies = { it },
            download = { songs -> downloads.add(songs.map { it.id }) }
        ).start()
        runCurrent()
        playlists.value = favorites(3L, 1L, 2L)
        settle()

        assertEquals(listOf(listOf(3L)), downloads)
    }

    @Test
    fun `quick additions become one batch and an undone one is skipped`() = runTest {
        startAutoDownload()

        playlists.value = favorites(3L, 1L, 2L)
        advanceTimeBy(300.milliseconds)
        playlists.value = favorites(4L, 3L, 1L, 2L)
        advanceTimeBy(300.milliseconds)
        playlists.value = favorites(5L, 4L, 1L, 2L)
        settle()

        assertEquals(listOf(listOf(5L, 4L)), downloads)
    }

    @Test
    fun `removing and adding a song again requests it again`() = runTest {
        startAutoDownload()

        playlists.value = favorites(2L)
        settle()
        playlists.value = favorites(1L, 2L)
        settle()

        assertEquals(listOf(listOf(1L)), downloads)
    }

    @Test
    fun `reordering or editing favorites downloads nothing`() = runTest {
        startAutoDownload()

        playlists.value = favorites(2L, 1L)
        settle()
        playlists.value = listOf(favoritePlaylist(listOf(song(2L).copy(customName = "Renamed"), song(1L))))
        settle()

        assertEquals(emptyList<List<Long>>(), downloads)
    }

    @Test
    fun `other playlists are ignored`() = runTest {
        startAutoDownload()

        playlists.value = playlists.value + LocalPlaylist(id = 10L, name = "Other", songs = mutableListOf(song(9L)))
        settle()

        assertEquals(emptyList<List<Long>>(), downloads)
    }

    @Test
    fun `songs added while the setting is off are never downloaded`() = runTest {
        enabled.value = false
        startAutoDownload()
        playlists.value = favorites(3L, 1L, 2L)
        settle()

        enabled.value = true
        settle()
        assertEquals(emptyList<List<Long>>(), downloads)

        playlists.value = favorites(4L, 3L, 1L, 2L)
        settle()
        assertEquals(listOf(listOf(4L)), downloads)

        enabled.value = false
        settle()
        playlists.value = favorites(5L, 4L, 3L, 1L, 2L)
        settle()
        assertEquals(listOf(listOf(4L)), downloads)
    }

    @Test
    fun `a library that loads late is not taken for new favorites`() = runTest {
        ready.value = false
        playlists.value = emptyList()
        startAutoDownload()

        playlists.value = favorites(1L, 2L)
        ready.value = true
        settle()
        assertEquals(emptyList<List<Long>>(), downloads)

        playlists.value = favorites(3L, 1L, 2L)
        settle()
        assertEquals(listOf(listOf(3L)), downloads)
    }

    @Test
    fun `songs that could not be queued are retried until they are`() = runTest {
        var attempts = 0
        startAutoDownload { songs ->
            when (attempts++) {
                0 -> error("database unavailable")
                1 -> false
                else -> downloads.add(songs.map { it.id })
            }
        }

        playlists.value = favorites(3L, 1L, 2L)
        settle()
        assertEquals(1, attempts)
        advanceTimeBy(RETRY_DELAY)
        assertEquals(2, attempts)
        advanceTimeBy(RETRY_DELAY)
        assertEquals(listOf(listOf(3L)), downloads)

        advanceTimeBy(RETRY_DELAY * 3)
        assertEquals(3, attempts)
    }

    @Test
    fun `a waiting retry does not hold back later additions`() = runTest {
        var available = false
        startAutoDownload { songs -> available && downloads.add(songs.map { it.id }) }
        playlists.value = favorites(3L, 1L, 2L)
        settle()

        available = true
        playlists.value = favorites(4L, 3L, 1L, 2L)
        settle()

        assertEquals(listOf(listOf(4L, 3L)), downloads)
    }

    @Test
    fun `a song removed before its retry is not downloaded`() = runTest {
        var available = false
        startAutoDownload { songs -> available && downloads.add(songs.map { it.id }) }
        playlists.value = favorites(3L, 1L, 2L)
        settle()

        playlists.value = favorites(1L, 2L)
        settle()
        available = true
        advanceTimeBy(RETRY_DELAY * 2)

        assertEquals(emptyList<List<Long>>(), downloads)
    }

    @Test
    fun `an addition is remembered at once and forgotten when it is queued`() = runTest {
        startAutoDownload()

        playlists.value = favorites(3L, 1L, 2L)
        runCurrent()
        assertEquals(setOf(song(3L).stableKey()), pending.keys)
        assertEquals(emptyList<List<Long>>(), downloads)

        settle()
        assertEquals(listOf(listOf(3L)), downloads)
        assertEquals(emptySet<String>(), pending.keys)
    }

    @Test
    fun `an addition the last run did not queue is picked up after a restart`() = runTest {
        pending.keys = setOf(song(3L).stableKey(), song(9L).stableKey())
        playlists.value = favorites(3L, 1L, 2L)

        startAutoDownload()

        assertEquals(listOf(listOf(3L)), downloads)
        assertEquals(emptySet<String>(), pending.keys)
    }

    @Test
    fun `turning the setting off drops additions that were not queued`() = runTest {
        startAutoDownload { false }
        playlists.value = favorites(3L, 1L, 2L)
        settle()
        assertEquals(setOf(song(3L).stableKey()), pending.keys)

        enabled.value = false
        settle()

        assertEquals(emptySet<String>(), pending.keys)
    }

    @Test
    fun `existing songs the user chose are continued after a restart`() = runTest {
        startAutoDownload()
        var available = false
        val choice = backgroundScope.launch { queueChosenFavorites(listOf(song(1L)), pending) { available } }
        settle()

        playlists.value = favorites(3L, 1L, 2L)
        settle()
        assertEquals(listOf(listOf(3L)), downloads)
        assertEquals(setOf(song(1L).stableKey()), pending.keys)

        choice.cancel()
        startAutoDownload()
        assertEquals(listOf(listOf(3L), listOf(1L)), downloads)
        assertEquals(emptySet<String>(), pending.keys)

        available = true
        queueChosenFavorites(listOf(song(2L)), pending) { available }
        assertEquals(emptySet<String>(), pending.keys)
    }

    private fun favorites(vararg ids: Long): List<LocalPlaylist> = listOf(favoritePlaylist(ids.map(::song)))

    private fun favoritePlaylist(songs: List<SongItem>) =
        LocalPlaylist(id = FavoritesPlaylist.SYSTEM_ID, name = "我喜欢的音乐", songs = songs.toMutableList())

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "netease",
        albumId = 0L,
        durationMs = 1_000L,
        coverUrl = null
    )
}
