package moe.ouom.neriplayer.ui.screen.nowplaying

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.MainTabDetailHandoff
import moe.ouom.neriplayer.ui.navigation.resolveMainTabDetailHandoff
import moe.ouom.neriplayer.ui.navigation.transparentNavigationDepth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingArtistNavigationTest {

    @Test
    fun `scanned local folder song is identified as local artist navigation source`() {
        val localSong = localFolderSong(id = 1L, name = "Track", artist = "Local Singer")

        assertTrue(isLocalArtistNavigationSource(localSong))
        assertEquals(
            ArtistNavigationTarget.LOCAL_ARTIST,
            resolveArtistNavigationTarget(localSong, offlineMode = false)
        )
    }

    @Test
    fun `online platform songs keep platform targets online and local files fall back offline or local-only`() {
        val neteaseOnline = SongItem(
            id = 100L,
            name = "Netease Track",
            artist = "Netease Artist",
            album = PlayerManager.NETEASE_SOURCE_TAG,
            albumId = 10L,
            durationMs = 200_000L,
            coverUrl = null,
            channelId = "netease",
            neteaseArtists = listOf(NeteaseArtistSummary(id = 1L, name = "Netease Artist"))
        )
        val managedNeteaseDownload = neteaseOnline.copy(
            localFilePath = "/storage/emulated/0/Music/NetEase - Netease Artist - Netease Track.mp3",
            localFileName = "NetEase - Netease Artist - Netease Track.mp3",
            mediaUri = "/storage/emulated/0/Music/NetEase - Netease Artist - Netease Track.mp3"
        )
        val biliSong = SongItem(
            id = 200L,
            name = "Bili Track",
            artist = "Uploader",
            album = "${PlayerManager.BILI_SOURCE_TAG}BV1xx",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null,
            channelId = "bilibili"
        )
        val ytSong = SongItem(
            id = 300L,
            name = "YT Track",
            artist = "Creator",
            album = "YouTube Music",
            albumId = 0L,
            durationMs = 190_000L,
            coverUrl = null,
            channelId = "youtubeMusic"
        )
        val serverSong = SongItem(
            id = 400L,
            name = "Server Track",
            artist = "Server Artist",
            album = "Server Album",
            albumId = 0L,
            durationMs = 210_000L,
            coverUrl = null,
            channelId = "subsonic"
        )

        assertFalse(isLocalArtistNavigationSource(neteaseOnline))
        assertFalse(isLocalArtistNavigationSource(managedNeteaseDownload))
        assertFalse(isLocalArtistNavigationSource(biliSong))
        assertFalse(isLocalArtistNavigationSource(ytSong))
        assertFalse(isLocalArtistNavigationSource(serverSong))

        assertEquals(ArtistNavigationTarget.NETEASE_ARTIST, resolveArtistNavigationTarget(neteaseOnline, offlineMode = false))
        assertEquals(ArtistNavigationTarget.NETEASE_ARTIST, resolveArtistNavigationTarget(managedNeteaseDownload, offlineMode = false))
        assertEquals(ArtistNavigationTarget.BILI_UPLOADER, resolveArtistNavigationTarget(biliSong, offlineMode = false))
        assertEquals(ArtistNavigationTarget.YOUTUBE_CREATOR, resolveArtistNavigationTarget(ytSong, offlineMode = false))
        assertEquals(ArtistNavigationTarget.NONE, resolveArtistNavigationTarget(serverSong, offlineMode = false))
        assertEquals(ArtistNavigationTarget.NONE, resolveArtistNavigationTarget(null, offlineMode = false))

        assertEquals(ArtistNavigationTarget.LOCAL_ARTIST, resolveArtistNavigationTarget(managedNeteaseDownload, offlineMode = true))
        assertEquals(ArtistNavigationTarget.LOCAL_ARTIST, resolveArtistNavigationTarget(managedNeteaseDownload, offlineMode = false, localOnlyMode = true))
        assertEquals(ArtistNavigationTarget.NETEASE_ARTIST, resolveArtistNavigationTarget(neteaseOnline, offlineMode = true))
        assertEquals(ArtistNavigationTarget.NETEASE_ARTIST, resolveArtistNavigationTarget(neteaseOnline, offlineMode = false, localOnlyMode = true))
        assertEquals(ArtistNavigationTarget.NONE, resolveArtistNavigationTarget(serverSong, offlineMode = false, localOnlyMode = true))
    }

    @Test
    fun `resolveLocalArtistCandidates waits until playlists are ready and returns empty on timeout`() = runTest {
        val song = localFolderSong(id = 2L, name = "Song", artist = "Singer A")
        val playlistsFlow = MutableStateFlow<List<LocalPlaylist>>(emptyList())
        val readyFlow = MutableStateFlow(false)

        val deferred = async {
            resolveLocalArtistCandidates(
                song = song,
                playlistsFlow = playlistsFlow,
                readyFlow = readyFlow,
                unknownArtist = "Unknown Artist",
                readyTimeoutMs = 1_000L
            )
        }
        launch {
            delay(200L)
            playlistsFlow.value = listOf(LocalPlaylist(id = 1L, name = "Local", songs = mutableListOf(song)))
            readyFlow.value = true
        }
        advanceTimeBy(300L)
        advanceUntilIdle()
        assertEquals(listOf("Singer A"), deferred.await().map { it.name })

        val unreadyFlow = MutableStateFlow(false)
        val timedOut = async {
            resolveLocalArtistCandidates(
                song = song,
                playlistsFlow = playlistsFlow,
                readyFlow = unreadyFlow,
                unknownArtist = "Unknown Artist",
                readyTimeoutMs = 500L
            )
        }
        advanceTimeBy(600L)
        advanceUntilIdle()
        assertTrue(timedOut.await().isEmpty())
    }

    @Test
    fun `navigation state opens single artist directly and uses picker for multiple artists`() = runTest {
        val solo = localFolderSong(id = 3L, name = "Solo", artist = "Artist A")
        val duet = localFolderSong(id = 4L, name = "Duet", artist = "Artist A / Artist B")
        var activeSong: SongItem? = solo
        val entered = mutableListOf<String>()
        var navigatedUp = 0
        var unavailableCount = 0
        var candidates: List<LocalArtistSummary> = listOf(LocalArtistSummary("Artist A", listOf(solo)))

        val state = LocalArtistNavigationState(
            currentSong = { activeSong },
            onEnterLocalArtist = { entered += it },
            onNavigateUp = { navigatedUp += 1 },
            resolveCandidates = { candidates },
            showUnavailable = { unavailableCount += 1 },
            scope = this
        )

        state.open(solo)
        advanceUntilIdle()
        assertEquals(listOf("Artist A"), entered)
        assertEquals(1, navigatedUp)
        assertTrue(state.pickerCandidates.isEmpty())

        activeSong = duet
        candidates = listOf(
            LocalArtistSummary("Artist A", listOf(solo, duet)),
            LocalArtistSummary("Artist B", listOf(duet))
        )
        state.open(duet)
        advanceUntilIdle()
        assertEquals(listOf("Artist A", "Artist B"), state.pickerCandidates.map { it.name })
        assertEquals(1, entered.size)

        state.select(candidates[1])
        assertTrue(state.pickerCandidates.isEmpty())
        assertEquals(listOf("Artist A", "Artist B"), entered)
        assertEquals(2, navigatedUp)

        candidates = emptyList()
        state.open(duet)
        advanceUntilIdle()
        assertEquals(1, unavailableCount)
        assertEquals(2, navigatedUp)
    }

    @Test
    fun `navigation state ignores stale result after track change and no-ops without navigator`() = runTest {
        val first = localFolderSong(id = 5L, name = "First", artist = "Artist One")
        val second = localFolderSong(id = 6L, name = "Second", artist = "Artist Two")
        var activeSong: SongItem? = first
        val gate = CompletableDeferred<List<LocalArtistSummary>>()
        val entered = mutableListOf<String>()
        var unavailableCount = 0

        val state = LocalArtistNavigationState(
            currentSong = { activeSong },
            onEnterLocalArtist = { entered += it },
            onNavigateUp = {},
            resolveCandidates = { gate.await() },
            showUnavailable = { unavailableCount += 1 },
            scope = this
        )

        state.open(first)
        activeSong = second
        gate.complete(listOf(LocalArtistSummary("Artist One", listOf(first))))
        advanceUntilIdle()

        assertTrue(entered.isEmpty())
        assertTrue(state.pickerCandidates.isEmpty())
        assertEquals(0, unavailableCount)

        var resolvedInPreview = false
        val previewState = LocalArtistNavigationState(
            currentSong = { first },
            onEnterLocalArtist = null,
            onNavigateUp = {},
            resolveCandidates = {
                resolvedInPreview = true
                emptyList()
            },
            showUnavailable = { unavailableCount += 1 },
            scope = this
        )
        previewState.open(first)
        advanceUntilIdle()
        assertFalse(resolvedInPreview)
        assertEquals(0, unavailableCount)
    }

    @Test
    fun `local artist detail route participates in transparent main tab detail motion`() {
        assertEquals(1, transparentNavigationDepth(Destinations.LocalArtistDetail.route))
        assertEquals(
            MainTabDetailHandoff.OPEN_DETAIL,
            resolveMainTabDetailHandoff(Destinations.Library.route, Destinations.LocalArtistDetail.route)
        )
        assertEquals(
            MainTabDetailHandoff.RETURN_TO_TAB,
            resolveMainTabDetailHandoff(Destinations.LocalArtistDetail.route, Destinations.Library.route)
        )
    }

    private fun localFolderSong(id: Long, name: String, artist: String): SongItem = SongItem(
        id = id,
        name = name,
        artist = artist,
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        albumId = 0L,
        durationMs = 240_000L,
        coverUrl = null,
        mediaUri = "content://media/external/audio/media/$id",
        localFilePath = "/storage/emulated/0/Music/$name.mp3",
        channelId = "local",
        audioId = id.toString()
    )
}
