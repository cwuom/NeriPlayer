package moe.ouom.neriplayer.ui.viewmodel.nowplaying

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseLikeSyncResult
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseRemotePlaylist
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.ui.i18n.UiText
import org.junit.Assert.*
import org.junit.Test
import moe.ouom.neriplayer.common.R as CoreCommonR

@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingNeteasePlaylistOwnerTest {
    private val song = SongItem(123L, "Song", "Artist", "Album", 1L, 120_000L, null, channelId = "netease")
    private val audio = PlaybackAudioInfo(PlaybackAudioSource.NETEASE)
    private val playlist = NeteaseRemotePlaylist(42L, "My playlist", 2)

    @Test
    fun `a NetEase song stays available whatever source is playing it`() {
        for (source in PlaybackAudioSource.entries) {
            assertEquals(source.name, 123L, neteaseCollectionSongId(song, audio.copy(source = source)))
        }
        assertEquals(123L, neteaseCollectionSongId(song, null))
        val localMatch = PlaybackAudioInfo(PlaybackAudioSource.LOCAL, isNeteaseLocalFallback = true)
        assertEquals(123L, neteaseCollectionSongId(song, localMatch))
        assertEquals(123L, neteaseCollectionSongId(song.copy(channelId = null), audio.copy(source = PlaybackAudioSource.BILIBILI)))
        assertNull(neteaseCollectionSongId(null, audio))
        assertNull(neteaseCollectionSongId(song.copy(id = 0L), audio))
    }

    @Test
    fun `a conflicting audio id never changes which song is added`() {
        val restored = song.copy(channelId = null, audioId = "456")
        for (source in PlaybackAudioSource.entries) {
            assertEquals(source.name, 123L, neteaseCollectionSongId(restored, audio.copy(source = source)))
        }
        assertEquals(123L, neteaseCollectionSongId(restored, null))
    }

    @Test
    fun `downloaded NetEase songs use the id they were downloaded from`() {
        val local = PlaybackAudioInfo(PlaybackAudioSource.LOCAL)
        val downloaded = song.copy(id = 9L, channelId = null, localFilePath = "/music/song.flac", sourceStableKey = "123|netease|")
        assertEquals(123L, neteaseCollectionSongId(downloaded, local))
        assertNull(neteaseCollectionSongId(downloaded.copy(sourceStableKey = null), local))
        assertNull(neteaseCollectionSongId(downloaded.copy(sourceStableKey = "123|bilibili|"), local))
    }

    @Test
    fun `a podcast episode is not a song that can be added`() {
        val episode = song.copy(artist = "Night Harbour", album = "NeteaseNight Harbour", albumId = 0L)
        for (source in PlaybackAudioSource.entries) {
            assertNull(source.name, neteaseCollectionSongId(episode, audio.copy(source = source)))
        }
        val downloaded = episode.copy(id = 9L, channelId = null, album = "Night Harbour", localFilePath = "/music/episode.mp3",
            sourceStableKey = "123|netease|")
        assertNull(neteaseCollectionSongId(downloaded, PlaybackAudioInfo(PlaybackAudioSource.LOCAL)))
    }

    @Test
    fun `songs from other platforms stay unavailable even with NetEase lyrics and artwork`() {
        val matched = song.copy(matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = "123",
            coverUrl = "https://p1.music.126.net/cover.jpg")
        val bili = matched.copy(channelId = "bilibili", album = "Bilibili|1")
        assertNull(neteaseCollectionSongId(bili, audio.copy(source = PlaybackAudioSource.BILIBILI)))
        val youtube = matched.copy(channelId = "youtubeMusic", audioId = "dQw4w9WgXcQ")
        assertNull(neteaseCollectionSongId(youtube, audio.copy(source = PlaybackAudioSource.YOUTUBE_MUSIC)))
        val local = matched.copy(channelId = "local", localFilePath = "/music/song.flac")
        assertNull(neteaseCollectionSongId(local, audio.copy(source = PlaybackAudioSource.LOCAL)))
    }

    @Test
    fun `login and offline guards prevent requests both before loading and before submitting`() = runTest {
        var loggedIn = false
        var loads = 0
        var adds = 0
        val messages = mutableListOf<UiText>()
        val owner = NowPlayingNeteasePlaylistOwner(this, { loggedIn },
            { loads++; listOf(playlist) }, { _, _ -> adds++; result(added = 1) }, messages::add)
        owner.open(song, audio, offline = false)
        assertEquals(UiText.Resource(CoreCommonR.string.nowplaying_netease_playlist_login_required), messages.last())
        loggedIn = true
        owner.open(song, audio, offline = true)
        assertEquals(UiText.Resource(CoreCommonR.string.nowplaying_netease_playlist_offline), messages.last())
        runCurrent()
        assertEquals(0, loads)
        owner.open(song, audio, offline = false)
        runCurrent()
        owner.select(playlist, song, audio, offline = true)
        assertEquals(UiText.Resource(CoreCommonR.string.nowplaying_netease_playlist_offline), owner.state.value.error)
        loggedIn = false
        owner.select(playlist, song, audio, offline = false)
        runCurrent()
        assertEquals(UiText.Resource(CoreCommonR.string.nowplaying_netease_playlist_login_required), owner.state.value.error)
        assertEquals(1, loads)
        assertEquals(0, adds)
    }

    @Test
    fun `loading failure and empty playlists are recoverable without submitting`() = runTest {
        var fail = true
        val owner = NowPlayingNeteasePlaylistOwner(this, { true },
            { if (fail) error("network") else emptyList() }, { _, _ -> error("must not add") }, {})
        owner.open(song, audio, false)
        runCurrent()
        assertFalse(owner.state.value.loading)
        assertEquals(UiText.Resource(CoreCommonR.string.local_playlist_sync_netease_load_failed), owner.state.value.error)
        owner.dismiss()
        fail = false
        owner.open(song, audio, false)
        runCurrent()
        assertEquals(UiText.Resource(CoreCommonR.string.local_playlist_sync_netease_no_playlists), owner.state.value.error)
        owner.select(playlist, song, audio, false)
        assertFalse(owner.state.value.submitting)
    }

    @Test
    fun `dismissed late load cannot overwrite a reopened picker`() = runTest {
        val late = CompletableDeferred<List<NeteaseRemotePlaylist>>()
        var loads = 0
        val owner = NowPlayingNeteasePlaylistOwner(this, { true }, {
            if (++loads == 1) withContext(NonCancellable) { late.await() } else listOf(playlist)
        }, { _, _ -> error("must not add") }, {})
        owner.open(song, audio, false)
        runCurrent()
        owner.dismiss()
        val next = song.copy(id = 124L)
        owner.open(next, audio, false)
        runCurrent()
        late.complete(listOf(playlist.copy(id = 99L)))
        runCurrent()
        assertEquals(next, owner.state.value.song)
        assertEquals(listOf(playlist), owner.state.value.playlists)
    }

    @Test
    fun `changing the track drops an unsubmitted selection`() = runTest {
        val owner = NowPlayingNeteasePlaylistOwner(this, { true }, { listOf(playlist) },
            { _, _ -> error("must not add") }, {})
        owner.open(song, audio, false)
        runCurrent()
        owner.select(playlist, song.copy(id = 124L), audio, false)
        assertNull(owner.state.value.song)
        owner.open(song, audio, false)
        runCurrent()
        val bili = song.copy(channelId = "bilibili", album = "Bilibili|1")
        owner.updatePlayback(bili, audio.copy(source = PlaybackAudioSource.BILIBILI))
        assertNull(owner.state.value.song)
    }

    @Test
    fun `switching the source of the same song keeps the selection and adds the NetEase song`() = runTest {
        val submissions = mutableListOf<SongItem>()
        val owner = NowPlayingNeteasePlaylistOwner(this, { true }, { listOf(playlist) },
            { _, track -> submissions += track; result(added = 1) }, {})
        val switched = audio.copy(source = PlaybackAudioSource.BILIBILI)
        owner.open(song, audio, false)
        runCurrent()
        owner.updatePlayback(song, switched)
        assertEquals(song, owner.state.value.song)
        assertTrue(owner.select(playlist, song, switched, false))
        runCurrent()
        assertEquals(listOf(song), submissions)
    }

    @Test
    fun `a downloaded song is added with its NetEase id`() = runTest {
        val submissions = mutableListOf<SongItem>()
        val owner = NowPlayingNeteasePlaylistOwner(this, { true }, { listOf(playlist) },
            { _, track -> submissions += track; result(added = 1) }, {})
        val local = PlaybackAudioInfo(PlaybackAudioSource.LOCAL)
        val downloaded = song.copy(id = 9L, channelId = null, localFilePath = "/music/song.flac", sourceStableKey = "123|netease|")
        owner.open(downloaded, local, false)
        runCurrent()
        assertTrue(owner.select(playlist, downloaded, local, false))
        runCurrent()
        val submitted = submissions.single()
        assertEquals(123L, submitted.id)
        assertEquals("netease", submitted.channelId)
        assertNull(submitted.audioId)
    }

    @Test
    fun `submission uses original snapshot once even after playback changes or sheet dismissal`() = runTest {
        val completion = CompletableDeferred<NeteaseLikeSyncResult>()
        val submissions = mutableListOf<Pair<Long, SongItem>>()
        val messages = mutableListOf<UiText>()
        val owner = NowPlayingNeteasePlaylistOwner(this, { true }, { listOf(playlist) }, { id, track ->
            submissions += id to track
            completion.await()
        }, messages::add)
        owner.open(song, audio, false)
        runCurrent()
        owner.select(playlist, song, audio, false)
        owner.select(playlist, song, audio, false)
        owner.updatePlayback(song.copy(id = 124L), audio)
        owner.dismiss()
        owner.open(song.copy(id = 124L), audio, false)
        runCurrent()
        assertTrue(owner.state.value.submitting)
        assertNull(owner.state.value.song)
        assertEquals(listOf(playlist.id to song), submissions)
        completion.complete(result(added = 1))
        runCurrent()
        assertFalse(owner.state.value.submitting)
        assertEquals(UiText.Resource(CoreCommonR.string.nowplaying_netease_playlist_added, listOf(playlist.name)), messages.last())
    }

    @Test
    fun `restored tracks submit the playback id despite conflicting lyrics and audio metadata`() = runTest {
        val restored = song.copy(channelId = null, audioId = "456", matchedSongId = "789",
            matchedLyricSource = MusicPlatform.CLOUD_MUSIC)
        val submissions = mutableListOf<SongItem>()
        val owner = NowPlayingNeteasePlaylistOwner(this, { true }, { listOf(playlist) },
            { _, track -> submissions += track; result(added = 1) }, {})
        owner.open(restored, audio, false)
        runCurrent()
        assertTrue(owner.select(playlist, restored, audio, false))
        runCurrent()
        val submitted = submissions.single()
        assertEquals(restored.id, submitted.id)
        assertEquals("netease", submitted.channelId)
        assertNull(submitted.audioId)
    }

    @Test
    fun `submission failure allows retry and cancellation is not reported as failure`() = runTest {
        var cancel = false
        val messages = mutableListOf<UiText>()
        val owner = NowPlayingNeteasePlaylistOwner(this, { true }, { listOf(playlist) }, { _, _ ->
            if (cancel) throw CancellationException() else error("network")
        }, messages::add)
        owner.open(song, audio, false)
        runCurrent()
        owner.select(playlist, song, audio, false)
        runCurrent()
        assertFalse(owner.state.value.submitting)
        assertEquals(UiText.Resource(CoreCommonR.string.nowplaying_netease_playlist_failed, listOf(playlist.name)), messages.last())
        cancel = true
        messages.clear()
        owner.open(song, audio, false)
        runCurrent()
        owner.select(playlist, song, audio, false)
        runCurrent()
        assertFalse(owner.state.value.submitting)
        assertEquals(listOf(UiText.Resource(CoreCommonR.string.nowplaying_netease_playlist_adding, listOf(playlist.name))), messages)
    }

    @Test
    fun `result distinguishes success existing rejected and unverified outcomes`() {
        val outcomes = listOf(
            result(added = 1) to CoreCommonR.string.nowplaying_netease_playlist_added,
            result(existing = 1) to CoreCommonR.string.nowplaying_netease_playlist_existing,
            result(failed = 1) to CoreCommonR.string.nowplaying_netease_playlist_failed,
            result().copy(skippedUnsupported = 1) to CoreCommonR.string.nowplaying_netease_playlist_failed,
            result() to CoreCommonR.string.nowplaying_netease_playlist_failed
        )
        outcomes.forEach { (result, resource) ->
            assertEquals(UiText.Resource(resource, listOf(playlist.name)), neteasePlaylistCollectionResultText(result, playlist.name))
        }
    }

    private fun result(added: Int = 0, existing: Int = 0, failed: Int = 0) = NeteaseLikeSyncResult(
        totalSongs = 1, supportedSongs = 1, skippedUnsupported = 0,
        skippedExisting = existing, added = added, failed = failed, targetPlaylistId = playlist.id
    )
}
