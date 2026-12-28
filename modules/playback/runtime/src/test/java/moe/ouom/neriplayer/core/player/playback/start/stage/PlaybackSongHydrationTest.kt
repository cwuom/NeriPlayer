package moe.ouom.neriplayer.core.player.playback.start.stage

import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.song
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.withFixture
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.youtube
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 起播时补上的封面和文件信息：只补缺的，读得慢时不能盖掉后来的改动 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class PlaybackSongHydrationTest {
    private val playlists = mock(LocalPlaylistRepository::class.java)
    private val local = song(1L).copy(channelId = null, localFilePath = "/music/1.flac")

    @Test
    fun `a YouTube song without a cover gets the picture of its video`() {
        val picture = "https://i.ytimg.com/vi/abcdefghij1/hqdefault.jpg"

        assertEquals(listOf(picture to picture), coversFor(youtube(1L)))
        assertEquals(listOf(picture to picture), coversFor(youtube(1L).copy(coverUrl = "", customCoverUrl = " ")))
        assertEquals(listOf(picture to "https://first"), coversFor(youtube(1L).copy(originalCoverUrl = "https://first")))
    }

    @Test
    fun `a cover that is already there stays`() {
        assertEquals(emptyList<Any>(), coversFor(youtube(1L).copy(coverUrl = "https://own")))
        assertEquals(emptyList<Any>(), coversFor(youtube(1L).copy(customCoverUrl = "https://chosen")))
        assertEquals("the video is unknown", emptyList<Any>(), coversFor(youtube(1L).copy(mediaUri = null)))
        assertEquals("another service", emptyList<Any>(), coversFor(song(1L)))
    }

    @Test
    fun `what the file says reaches the queue, the player and the playlists`() = withFixture(local, song(2L)) {
        nowPlaying.publishCurrentSong(local)
        hydrate { song, _ -> song.copy(name = "From the file") }

        assertEquals(listOf("From the file", "Song 2"), queue.snapshot().playlist.map { it.name })
        assertEquals("From the file", nowPlaying.currentSong.value?.name)
        assertTrue(savedToPlaylists())
        assertTrue(didCall("PlayerStatePersistence.scheduleStatePersist"))
    }

    @Test
    fun `a song that is not playing yet is only changed in the queue`() = withFixture(local, song(2L)) {
        nowPlaying.publishCurrentSong(song(2L))
        hydrate { song, _ -> song.copy(name = "From the file") }

        assertEquals("From the file", queue.snapshot().playlist.first().name)
        assertEquals("Song 2", nowPlaying.currentSong.value?.name)
    }

    @Test
    fun `a file that says nothing new changes nothing`() = withFixture(local) {
        hydrate { song, _ -> song }
        assertNothingSaved()
    }

    @Test
    fun `whatever changed while the file was read wins`() {
        val meanwhile = listOf<Pair<String, SongPlaybackStartFixture.() -> Unit>>(
            "another song was started" to { attempt.advanceRequestToken() },
            "the song was edited in the queue" to { queue.publish(listOf(local.copy(name = "Edited")), 0) },
            "the song was edited in the player" to { nowPlaying.publishCurrentSong(local.copy(name = "Edited")) },
            "the song left the queue" to { queue.publish(emptyList(), -1) }
        )
        for ((change, happens) in meanwhile) withFixture(local) {
            nowPlaying.publishCurrentSong(local)
            hydrate { song, _ -> happens(); song.copy(name = "From the file") }

            assertFalse(change, queue.snapshot().playlist.any { it.name == "From the file" })
            assertNothingSaved()
        }
    }

    @Test
    fun `only the lyrics files are read for a download`() {
        for ((published, likely) in listOf(true to false, false to true, false to false)) withFixture(local) {
            answers["PlayerDownloadAccess.hasDownloadedSongCached"] = { published }
            answers["PlayerDownloadAccess.isLikelyManagedDownloadSongFast"] = { likely }
            var asDownload: Boolean? = null
            hydrate { song, managed -> asDownload = managed; song }

            assertEquals(published || likely, asDownload)
        }
    }

    private fun coversFor(song: SongItem): List<Pair<String?, String?>> {
        val covers = ArrayList<Pair<String?, String?>>()
        withFixture(song) {
            answers["SongMetadataPublication.hydrateSongMetadataImpl"] = { call ->
                covers += call.getArgument<SongItem>(1).let { it.coverUrl to it.originalCoverUrl }
                null
            }
            hydrate { local, _ -> error("not a local song: $local") }
        }
        return covers
    }

    private suspend fun SongPlaybackStartFixture.hydrate(read: (SongItem, Boolean) -> SongItem) {
        hydration(playlists, read).hydrate(0, queue.snapshot().playlist[0], attempt.requestToken)
        scope.coroutineContext.job.children.toList().joinAll()
    }

    private fun SongPlaybackStartFixture.assertNothingSaved() {
        assertFalse(savedToPlaylists())
        assertFalse(didCall("PlayerStatePersistence.scheduleStatePersist"))
    }

    private fun savedToPlaylists() = mockingDetails(playlists).invocations.any { it.method.name == "updateSongMetadata" }
}
