package moe.ouom.neriplayer.core.player.service.presentation

import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkOwner
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkSnapshot
import moe.ouom.neriplayer.core.player.service.car.UCAR_EXTRA_COLLECT_STATE
import moe.ouom.neriplayer.core.player.service.car.UCAR_METADATA_COLLECT_STATE
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.nullable
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.withSettings

/**
 * UCar 车联宿主（OPPO Car+ 等，也承载 CarLife 融合投屏）按元数据里的收藏键显示收藏按钮，
 * 这里固定收藏键的发布时机和收藏列表变化后的刷新。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UCarCollectPresentationTest {
    @Test
    fun `metadata carries the collect state of the current song`() = runTest {
        Builders().use { builders ->
            val current = song(1)
            val source = FakeSource(current)
            val owner = owner(source, backgroundScope)

            owner.updateMetadata()
            source.favorites = setOf(current.stableKey())
            owner.refreshFavoriteSongKeys()
            owner.invalidateMetadataSnapshot()
            owner.updateMetadata()

            assertEquals(listOf("0", "1"), builders.collectStates())
        }
    }

    @Test
    fun `songs that cannot be collected directly publish no collect key so the host hides the button`() = runTest {
        Builders().use { builders ->
            val owner = owner(FakeSource(song(1)).apply { playlistsReady = false }, backgroundScope)
            val localFile = song(2).copy(mediaUri = "/music/local.mp3", localFilePath = "/music/local.mp3")
            val localOwner = owner(FakeSource(localFile).apply { local = true }, backgroundScope)

            owner.updateMetadata()
            localOwner.updateMetadata()

            assertEquals(2, builders.metadataCount)
            assertEquals(emptyList<String?>(), builders.collectStates())
        }
    }

    @Test
    fun `a favorite change republishes metadata once through the playback state refresh`() = runTest {
        Builders().use { builders ->
            val current = song(1)
            val source = FakeSource(current)
            val owner = owner(source, backgroundScope)
            owner.updateMetadata()
            owner.updatePlaybackState(force = true, floatingLyricsEnabled = false)
            assertEquals(1, builders.metadataCount)

            source.favorites = setOf(current.stableKey())
            assertTrue(owner.refreshFavoriteSongKeys())
            owner.updatePlaybackState(force = true, floatingLyricsEnabled = false)
            owner.updatePlaybackState(force = true, floatingLyricsEnabled = false)

            assertEquals(listOf("0", "1"), builders.collectStates())
            assertEquals(2, builders.metadataCount)
        }
    }

    @Test
    fun `becoming collectable after playlists load adds the collect key`() = runTest {
        Builders().use { builders ->
            val source = FakeSource(song(1)).apply { playlistsReady = false }
            val owner = owner(source, backgroundScope)
            owner.updateMetadata()

            source.playlistsReady = true
            owner.updatePlaybackState(force = true, floatingLyricsEnabled = false)

            assertEquals(2, builders.metadataCount)
            assertEquals(listOf("0"), builders.collectStates())
        }
    }

    @Test
    fun `playback state refresh never publishes metadata before the first metadata snapshot`() = runTest {
        Builders().use { builders ->
            val owner = owner(FakeSource(song(1)), backgroundScope)

            owner.updatePlaybackState(force = true, floatingLyricsEnabled = false)

            assertEquals(0, builders.metadataCount)
        }
    }

    @Test
    fun `a rejected metadata publish is not retried on every playback state tick`() = runTest {
        Builders().use { builders ->
            val current = song(1)
            val source = FakeSource(current)
            val port = mock(PlaybackServicePresentationPort::class.java) { invocation ->
                check(invocation.method.name != "setMetadata") { "session released" }
                RETURNS_DEFAULTS.answer(invocation)
            }
            val owner = owner(source, backgroundScope, port)
            owner.updateMetadata()
            val attempts = builders.metadataCount

            source.favorites = setOf(current.stableKey())
            owner.refreshFavoriteSongKeys()
            repeat(3) { owner.updatePlaybackState(force = true, floatingLyricsEnabled = false) }

            assertEquals(attempts, builders.metadataCount)
            assertNull(owner.resolveUcarCollectTarget(current, request("1")))
        }
    }

    @Test
    fun `collect requests resolve to the requested state and only for collectable songs`() = runTest {
        Builders().use { collectRequestsResolve(backgroundScope) }
    }

    @Test
    fun `a collect request only applies to the song whose collect key is published`() = runTest {
        Builders().use {
            val shown = song(1)
            val source = FakeSource(shown)
            val owner = owner(source, backgroundScope)
            assertNull(owner.resolveUcarCollectTarget(shown, request("1")))

            owner.updateMetadata()
            assertEquals(true, owner.resolveUcarCollectTarget(shown, request("1")))
            // 请求排队期间已经切到下一首，但宿主看到的还是上一首
            assertNull(owner.resolveUcarCollectTarget(song(2), request("1")))

            source.song = song(2)
            owner.updateMetadata()
            assertNull(owner.resolveUcarCollectTarget(shown, request("1")))
            assertEquals(true, owner.resolveUcarCollectTarget(song(2), request("1")))
            assertEquals(listOf(source.song to true), owner.collected(request("1")))
            assertEquals(emptyList<Pair<SongItem, Boolean>>(), owner.collected(request("unknown")))

            owner.releaseSessionForDestroy()
            assertNull(owner.resolveUcarCollectTarget(song(2), request("1")))
        }
    }

    @Test
    fun `a song the player does not own publishes no collect key and accepts no request`() = runTest {
        Builders().use { builders ->
            val roomSong = song(1)
            val source = FakeSource(roomSong).apply { playerOwnsSong = false }
            val owner = owner(source, backgroundScope)

            owner.updateMetadata()
            owner.updatePlaybackState(force = true, floatingLyricsEnabled = false)

            assertEquals(1, builders.metadataCount)
            assertEquals(emptyList<String?>(), builders.collectStates())
            assertNull(owner.resolveUcarCollectTarget(roomSong, request("1")))
            assertEquals(emptyList<Pair<SongItem, Boolean>>(), owner.collected(request("1")))

            source.playerOwnsSong = true
            owner.updatePlaybackState(force = true, floatingLyricsEnabled = false)
            assertEquals(listOf("0"), builders.collectStates())
            assertEquals(true, owner.resolveUcarCollectTarget(roomSong, request("1")))
        }
    }

    private fun collectRequestsResolve(scope: CoroutineScope) {
        val current = song(1)
        val source = FakeSource(current)
        val owner = owner(source, scope)
        owner.updateMetadata()

        assertEquals(true, owner.resolveUcarCollectTarget(current, request("1")))
        assertEquals(false, owner.resolveUcarCollectTarget(current, request("0")))
        assertEquals(true, owner.resolveUcarCollectTarget(current, null))
        assertNull(owner.resolveUcarCollectTarget(current, request("unknown")))
        assertNull(owner.resolveUcarCollectTarget(null, request("1")))

        source.favorites = setOf(current.stableKey())
        owner.refreshFavoriteSongKeys()
        assertEquals(true, owner.resolveUcarCollectTarget(current, request("1")))
        assertEquals(false, owner.resolveUcarCollectTarget(current, null))

        source.playlistsReady = false
        assertNull(owner.resolveUcarCollectTarget(current, request("0")))
    }

    /** 车机请求最终写入收藏的曲目和状态 */
    private fun PlaybackServicePresentationOwner.collected(extras: Bundle): List<Pair<SongItem, Boolean>> =
        buildList { handleUcarCollect(extras) { song, favorite -> add(song to favorite) } }

    private fun request(state: String): Bundle = mock(Bundle::class.java).also {
        `when`(it.getString(UCAR_EXTRA_COLLECT_STATE)).thenReturn(state)
    }

    private fun owner(
        source: FakeSource,
        scope: CoroutineScope,
        port: PlaybackServicePresentationPort = mock(PlaybackServicePresentationPort::class.java),
    ): PlaybackServicePresentationOwner {
        val artwork = mock(PlaybackArtworkOwner::class.java)
        doReturn(PlaybackArtworkSnapshot(null, null, null, false, false, false))
            .`when`(artwork).observe(nullable(SongItem::class.java))
        return PlaybackServicePresentationOwner(source, port, artwork, scope)
    }

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 1, 10_000, null)

    private class FakeSource(var song: SongItem) : PlaybackServicePresentationSource {
        var favorites: Set<String> = emptySet()
        var playlistsReady = true
        var local = false
        var playerOwnsSong = true

        override fun playback() = PlaybackServicePlaybackSnapshot(
            song = song,
            playerSongPresent = playerOwnsSong,
            playerPositionMs = 0L,
            roomPositionMs = 0L,
            buffering = false,
            transportActive = false,
            enginePlaying = false,
            roomPlaying = false,
            playbackControlPlaying = false,
            audioRouteMuted = false,
            playbackSpeed = 1f,
            queue = listOf(song),
            queueIndex = 0,
        )
        override fun metadata() = PlaybackServiceMetadataInputs(ExternalBluetoothLyricPayload(), null, false)
        override fun timer() = PlaybackServiceTimerInputs(SleepTimerState(), "")
        override fun favoriteSongKeys() = favorites
        override fun localPlaylistsReady() = playlistsReady
        override fun isLocalSong(song: SongItem) = local
        override fun shareUrl(song: SongItem): String? = null
        override suspend fun setFloatingLyricsEnabled(enabled: Boolean) = Unit
    }

    private class Builders : AutoCloseable {
        private val metadata = mockConstruction(MediaMetadata.Builder::class.java,
            withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(mock(MediaMetadata::class.java))
        }
        private val states = mockConstruction(PlaybackState.Builder::class.java,
            withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(mock(PlaybackState::class.java))
        }
        private val customActions = mockConstruction(PlaybackState.CustomAction.Builder::class.java,
            withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(mock(PlaybackState.CustomAction::class.java))
        }
        val metadataCount: Int get() = metadata.constructed().size

        /** 每次元数据构建写入的收藏键，没有写入的构建不占位 */
        fun collectStates(): List<String?> = metadata.constructed().flatMap { builder ->
            mockingDetails(builder).invocations
                .filter { it.method.name == "putString" && it.arguments[0] == UCAR_METADATA_COLLECT_STATE }
                .map { it.arguments[1] as String? }
        }

        override fun close() {
            customActions.close()
            states.close()
            metadata.close()
        }
    }
}
