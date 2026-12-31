package moe.ouom.neriplayer.core.player.url.resolve

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.StoragePermissionFallback
import moe.ouom.neriplayer.data.model.playback.StoragePermissionScope
import moe.ouom.neriplayer.data.model.playback.storage.PlayerLocalPlaybackResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class LocalPlaybackUrlsLibraryCopyTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val shownErrors = mutableListOf<String>()
    private val lookups = mutableListOf<SongItem>()

    @Test
    fun `netease song without a download plays the readable copy from the local library`() = runTest {
        val copy = libraryCopy(temporaryFolder.newFile("copy.flac"))
        val downloads = FakeDownloads(indexed = PlayerLocalPlaybackResolution.NotIndexed)

        val result = urls(downloads, copy).checkLocalCache(NETEASE_SONG)

        assertEquals(File(copy.localFilePath!!).toURI().path, (result as SongUrlResult.Success).url.removePrefix("file://"))
        assertEquals(listOf(copy), downloads.permittedSongs)
        assertEquals(listOf(NETEASE_SONG), lookups)
        assertTrue(shownErrors.isEmpty())
    }

    @Test
    fun `download that went missing still falls back to the library copy`() = runTest {
        val copy = libraryCopy(temporaryFolder.newFile("copy.mp3"))
        val downloads = FakeDownloads(indexed = PlayerLocalPlaybackResolution.Missing)

        val result = urls(downloads, copy).checkLocalCache(NETEASE_SONG)

        assertTrue((result as SongUrlResult.Success).url.endsWith("/copy.mp3"))
    }

    @Test
    fun `unreadable or absent copy leaves the song to the online source without an error`() = runTest {
        val gone = libraryCopy(File(temporaryFolder.root, "gone.flac"))
        val unreadable = FakeDownloads(
            indexed = PlayerLocalPlaybackResolution.NotIndexed,
            permitted = { PlayerLocalPlaybackResolution.Missing }
        )
        val noCopy = FakeDownloads(indexed = PlayerLocalPlaybackResolution.NotIndexed)

        assertNull(urls(unreadable, gone).checkLocalCache(NETEASE_SONG))
        assertNull(urls(noCopy, copy = null).checkLocalCache(NETEASE_SONG))

        assertEquals(listOf(gone), unreadable.permittedSongs)
        assertTrue(noCopy.permittedSongs.isEmpty())
        assertTrue(shownErrors.isEmpty())
    }

    @Test
    fun `indexed download is used before the library is consulted`() = runTest {
        val download = temporaryFolder.newFile("download.flac")
        val copy = libraryCopy(temporaryFolder.newFile("copy.flac"))
        val downloads = FakeDownloads(indexed = PlayerLocalPlaybackResolution.Playable(download.absolutePath))

        val result = urls(downloads, copy).checkLocalCache(NETEASE_SONG)

        assertEquals(download.absolutePath, (result as SongUrlResult.Success).url)
        assertTrue(lookups.isEmpty())
        assertTrue(downloads.permittedSongs.isEmpty())
    }

    @Test
    fun `a readable local file still needs permission from the download host`() = runTest {
        val song = libraryCopy(temporaryFolder.newFile("blocked.flac"))
        val downloads = FakeDownloads(PlayerLocalPlaybackResolution.NotIndexed) {
            PlayerLocalPlaybackResolution.TemporarilyUnavailable("pending commit")
        }
        val playback = LocalPlaybackResolverFixture(downloads)

        assertSame(SongUrlResult.Failure, playback.resolver.resolveSongUrl(song))

        assertEquals(List(LOCAL_LOOKUPS_WITH_RETRIES) { song }, downloads.permittedSongs)
        val error = PlayerEvent.ShowError("res-${CoreCommonR.string.player_playback_local_file_retry}")
        assertEquals(listOf(error), playback.events)
        verifyNoInteractions(playback.netease)
    }

    @Test
    fun `a confirmed missing file still explains that the source is gone`() = runTest {
        val song = libraryCopy(File(temporaryFolder.root, "gone.flac")).copy(sourceStableKey = null)
        val playback = LocalPlaybackResolverFixture(FakeDownloads(PlayerLocalPlaybackResolution.NotIndexed) {
            PlayerLocalPlaybackResolution.Missing
        })

        assertSame(SongUrlResult.Failure, playback.resolver.resolveSongUrl(song))
        val missing = PlayerEvent.ShowError("res-${CoreCommonR.string.player_playback_local_file_unavailable}")
        assertEquals(listOf(missing), playback.events)
        verifyNoInteractions(playback.netease)
    }

    @Test
    fun `a busy indexed download blocks a direct stream even after retries`() = runTest {
        val song = NETEASE_SONG.copy(streamUrl = "https://cdn.test/song.flac")
        val downloads = FakeDownloads(PlayerLocalPlaybackResolution.TemporarilyUnavailable("busy"))
        val playback = LocalPlaybackResolverFixture(downloads)

        assertSame(SongUrlResult.Failure, playback.resolver.resolveSongUrl(song))

        assertEquals(List(LOCAL_LOOKUPS_WITH_RETRIES) { song }, downloads.indexedSongs)
        assertEquals(listOf(PlayerEvent.ShowError("res-${CoreCommonR.string.error_no_play_url}")), playback.events)
        verifyNoInteractions(playback.netease)
    }

    @Test
    fun `a lost download grant reports the directory and allows streaming`() = runTest {
        val song = NETEASE_SONG.copy(streamUrl = "https://cdn.test/song.flac")
        val downloads = FakeDownloads(PlayerLocalPlaybackResolution.PermissionLost("revoked"))
        val playback = LocalPlaybackResolverFixture(downloads)

        val result = playback.resolver.resolveSongUrl(song) as SongUrlResult.Success

        assertEquals(song.streamUrl, result.url)
        assertEquals(listOf(song), downloads.indexedSongs)
        val lost = PlayerEvent.StoragePermissionLost(StoragePermissionScope.DOWNLOAD_DIRECTORY, StoragePermissionFallback.STREAMING)
        assertEquals(listOf(lost), playback.events)
    }

    private fun urls(downloads: PlayerDownloadAccess, copy: SongItem?): LocalPlaybackUrls {
        val engine = mock(PlayerEngineHandles::class.java).also {
            `when`(it.application).thenReturn(ApplicationProvider.getApplicationContext<Application>())
        }
        return LocalPlaybackUrls(
            engine = engine,
            downloads = { downloads },
            nowPlaying = NowPlayingStateOwner(),
            currentMedia = CurrentPlaybackMediaOwner(),
            storagePermissionEvents = mock(StoragePermissionEvents::class.java),
            events = object : PlaybackUrlEventsPort {
                override fun getLocalizedString(resId: Int, vararg args: Any): String = "res-$resId"

                override fun postPlayerEvent(event: PlayerEvent) {
                    if (event is PlayerEvent.ShowError) shownErrors += event.message
                }
            },
            libraryCopy = { song -> lookups += song; copy }
        )
    }

    private fun libraryCopy(file: File) = SongItem(
        id = 99L, name = "Song", artist = "Artist", album = "__local_files__", albumId = 0L,
        durationMs = 240_000L, coverUrl = null, mediaUri = file.absolutePath, localFilePath = file.absolutePath,
        channelId = "local", audioId = "99", sourceStableKey = "347230|netease|"
    )

    internal class FakeDownloads(
        private val indexed: PlayerLocalPlaybackResolution,
        private val permitted: (String?) -> PlayerLocalPlaybackResolution = { reference ->
            reference?.let(PlayerLocalPlaybackResolution::Playable) ?: PlayerLocalPlaybackResolution.Missing
        }
    ) : PlayerDownloadAccess by mock(PlayerDownloadAccess::class.java) {
        val permittedSongs = mutableListOf<SongItem>()
        val indexedSongs = mutableListOf<SongItem>()

        override fun resolveIndexedLocalPlaybackReference(context: Context, song: SongItem): PlayerLocalPlaybackResolution {
            indexedSongs += song
            return indexed
        }

        override suspend fun resolvePermittedLocalPlayback(
            context: Context,
            song: SongItem,
            rawLocalReference: String?,
            sourceContext: ResolvedLocalMediaSource?
        ): PlayerLocalPlaybackResolution {
            permittedSongs += song
            return permitted(rawLocalReference)
        }
    }

    private companion object {
        const val LOCAL_LOOKUPS_WITH_RETRIES = 1 + 6
        val NETEASE_SONG = SongItem(
            id = 347230L, name = "Song", artist = "Artist", album = "Netease", albumId = 0L,
            durationMs = 240_000L, coverUrl = null, channelId = "netease"
        )
    }
}
