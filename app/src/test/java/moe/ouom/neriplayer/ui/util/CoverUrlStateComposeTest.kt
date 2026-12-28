package moe.ouom.neriplayer.ui.util

import android.content.Context
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.reorder.rememberLocalPlaylistReorderCoverPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito

class CoverUrlStateComposeTest {
    @Test
    fun `scroll fallback switches read each header signature only once per snapshot`() = runTest {
        val track = SongItem(1L, "Track", "Artist", "Album", 0L, 1000L, null)
        val tail = Mockito.spy(track.copy(id = 10_000L))
        val songs = MutableList(9_999) { track.copy(id = it + 1L) }.apply { add(tail) }
        val playlist = LocalPlaylist(74_125L, "Large", songs)
        val fixture = CoverCompositionFixture(this)
        try {
            val snapshot = fixture.header(playlist, idle = true)
            repeat(5) {
                assertSame(snapshot, fixture.header(playlist, idle = false))
                assertSame(snapshot, fixture.header(playlist, idle = true))
            }
            // 两份签名都读封面，只有解析签名会读原歌手
            Mockito.verify(tail, Mockito.times(2)).coverUrl
            Mockito.verify(tail, Mockito.times(1)).originalArtist
            val before = playlistCoverResolutionCacheKey(playlist)
            songs[songs.lastIndex] = track.copy(id = 10_000L, coverUrl = "tail.jpg")
            assertNotEquals(before, playlistCoverResolutionCacheKey(playlist))
            assertEquals(before, playlistCoverResolutionCacheKey(snapshot))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `tail metadata and mutable extra candidates invalidate the appropriate header keys`() = runTest {
        val track = SongItem(1L, "Track", "Artist", "Album", 0L, 1000L, null)
        val playlist = LocalPlaylist(74_126L, "Header", MutableList(32) { track.copy(id = it + 1L) })
        val fixture = CoverCompositionFixture(this)
        try {
            fun snapshot(tail: SongItem): LocalPlaylist {
                val songs = playlist.songs.toMutableList().apply { add(tail) }
                return fixture.header(playlist.copy(songs = songs), idle = true)
            }
            val tail = track.copy(id = 33L)
            val initial = snapshot(tail)
            assertThrows(UnsupportedOperationException::class.java) { initial.songs[0] = tail }
            val renamed = snapshot(tail.copy(name = "Renamed"))
            assertEquals(playlistCoverVisualSignature(initial.songs), playlistCoverVisualSignature(renamed.songs))
            assertNotEquals(playlistCoverResolutionCacheKey(initial), playlistCoverResolutionCacheKey(renamed))
            for (updated in listOf(tail.copy(coverUrl = "new.jpg"), tail.copy(explicitLocalSourceReference = "new.mp3"))) {
                val next = snapshot(updated)
                assertNotEquals(playlistCoverVisualSignature(initial.songs), playlistCoverVisualSignature(next.songs))
                assertNotEquals(playlistCoverResolutionCacheKey(initial), playlistCoverResolutionCacheKey(next))
            }
            val extra = mutableListOf(track)
            val before = playlistCoverResolutionCacheKey(initial, extra)
            extra[0] = track.copy(coverUrl = "extra.jpg")
            assertNotEquals(before, playlistCoverResolutionCacheKey(initial, extra))
            val newer = initial.copy(modifiedAt = initial.modifiedAt + 1)
            assertNotEquals(before, playlistCoverResolutionCacheKey(newer, listOf(track)))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `restoring known empty local artwork clears the mounted display resolver immediately`() = runTest {
        val edited = SongItem(
            id = 74_123L,
            name = "Restore cover",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 60_000L,
            coverUrl = null,
            mediaUri = "content://cover-reset-test/audio/74123",
            customCoverUrl = "file:///cover-reset-test/edited.jpg",
            originalCoverUrl = "",
            channelId = "local",
            audioId = "74123"
        )
        val fixture = CoverCompositionFixture(this)
        try {
            assertEquals(edited.customCoverUrl, fixture.compose(edited))

            val loading = edited.copy(customCoverUrl = null, originalCoverUrl = null)
            assertEquals(edited.customCoverUrl, fixture.compose(loading))

            val restored = loading.copy(originalCoverUrl = "")
            assertNull(fixture.compose(restored))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `restoring blank local artwork fields clears the mounted display resolver`() = runTest {
        val edited = SongItem(
            id = 74_124L,
            name = "Restore blank cover",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 60_000L,
            coverUrl = null,
            mediaUri = "content://cover-reset-test/audio/74124",
            customCoverUrl = "file:///cover-reset-test/edited-blank.jpg",
            originalCoverUrl = "",
            channelId = "local",
            audioId = "74124"
        )
        val blankArtworkFields = listOf(
            "" to null,
            null to "",
            "" to "",
            " \t " to null,
            null to " \t "
        )
        for ((coverUrl, customCoverUrl) in blankArtworkFields) {
            val fixture = CoverCompositionFixture(this)
            try {
                assertEquals(edited.customCoverUrl, fixture.compose(edited))

                val restored = edited.copy(coverUrl = coverUrl, customCoverUrl = customCoverUrl)
                assertNull("coverUrl=$coverUrl customCoverUrl=$customCoverUrl", fixture.compose(restored))
            } finally {
                fixture.close()
            }
        }
    }

    private class CoverCompositionFixture(scope: CoroutineScope) {
        private val recomposer = Recomposer(scope.coroutineContext)
        private val composition = Composition(EmptyApplier(), recomposer)
        private val context = Mockito.mock(Context::class.java).also {
            Mockito.`when`(it.applicationContext).thenReturn(it)
        }
        private val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle = Mockito.mock(Lifecycle::class.java)
        }

        fun header(playlist: LocalPlaylist, idle: Boolean): LocalPlaylist {
            lateinit var snapshot: LocalPlaylist
            composition.setContent {
                CompositionLocalProvider(LocalContext provides context, LocalLifecycleOwner provides owner) {
                    snapshot = rememberLocalPlaylistReorderCoverPlaylist(playlist, playlist.songs, freezeOrder = false)
                    rememberPlaylistDisplayCoverUrl(snapshot, resolveLocalFallback = idle, allowEmbeddedCoverFallback = idle)
                }
            }
            return snapshot
        }

        fun compose(song: SongItem): String? {
            var result: String? = null
            composition.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    result = rememberSongDisplayCoverUrl(
                        song = song,
                        resolveLocalFallback = false,
                        downloadPresenceVersion = 0,
                        allowEmbeddedCoverFallback = false,
                        localAssetGeneration = "cover-reset-composition"
                    )
                }
            }
            return result
        }

        suspend fun close() {
            composition.dispose()
            recomposer.cancel()
            recomposer.join()
        }
    }

    private class EmptyApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
}
