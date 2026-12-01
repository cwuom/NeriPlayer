package moe.ouom.neriplayer.core.player.lan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.lan.artwork.loadLanQueueArtwork
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.lanltw.protocol.LanCodec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanQueueArtworkRoundTripTest {
    @After fun clear() = LanPlaybackBinding.clear()

    @Test fun privateDisplayOverridesDoNotHidePublicBiliAndYouTubeCoversFromMembers() {
        val originals = songs().map { it.copy(customCoverUrl = "/data/user/0/host/cache/lan-cover.png") }
        val tracks = originals.map { requireNotNull(LanPlaybackBinding.track(it)) }
        val queue = LanQueueState(entries = tracks.mapIndexed { index, track ->
            LanQueueEntry("$index", track)
        }, currentId = "0")
        val decoded = requireNotNull(LanCodec.decode(LanCodec.encode(LanMessage("LAN_QUEUE_STATE", queueState = queue))))
        val memberSongs = LanPlayerQueueBinding.accept(requireNotNull(decoded.queueState), false) { track ->
            with(PlayerListenTogetherSongMapper) { track.toSongItem() }
        }
        assertEquals(originals.map { it.coverUrl }, memberSongs.map { it.coverUrl })
        assertEquals(originals.map { it.coverUrl }, memberSongs.map { LanPlaybackBinding.track(it)?.coverUrl })
    }

    @Test
    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun publicThumbnailBytesComeFromTheSharedCover() {
        val song = songs().first().copy(customCoverUrl = "/unused/local-cover.png")
        val sharedCover = requireNotNull(LanPlaybackBinding.track(song)?.coverUrl)
        val app = PlayerTestEnvironment.application
        val artwork = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val previousQueue = PlayerManager.currentQueueSnapshot()
        val presentation = mock(PlayerPresentationHost::class.java)
        PlayerTestEnvironment.install(presentation = presentation)
        try {
            FakeExoPlayer().installInto(PlayerManager) {
                PlayerManager.publishCurrentQueue(listOf(song), 0)
                runBlocking {
                    `when`(presentation.loadArtwork(app, sharedCover, 128)).thenReturn(artwork)

                    val bytes = checkNotNull(loadLanQueueArtwork(sharedCover, 128)) {
                        "the shared cover must supply the thumbnail bytes"
                    }
                    val thumbnail = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    try {
                        assertEquals(Color.BLUE, thumbnail.getPixel(0, 0))
                    } finally {
                        thumbnail.recycle()
                    }
                }
            }
        } finally {
            PlayerManager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
            PlayerTestEnvironment.reset()
            artwork.recycle()
        }
    }

    @Test fun aMissingPublicBaseCoverFallsBackToThePublicOriginalWithoutSharingPrivateReferences() {
        for (song in songs()) {
            val private = song.copy(coverUrl = null, customCoverUrl = "content://host-private/cover",
                originalCoverUrl = song.coverUrl)
            val track = requireNotNull(LanPlaybackBinding.track(private))
            assertEquals(song.coverUrl, track.coverUrl)
            assertNull(track.mediaUri)
            assertNull(track.streamUrl)
        }
    }

    @Test fun publicCustomCoversRetainTheirPriorityAndPrivateOnlyCoversRemainAbsent() {
        val song = songs().first()
        val custom = "https://i1.hdslb.com/bfs/archive/custom.webp"
        assertEquals(custom, LanPlaybackBinding.track(song.copy(customCoverUrl = custom))?.coverUrl)
        assertNull(LanPlaybackBinding.track(song.copy(coverUrl = null, originalCoverUrl = null,
            customCoverUrl = "/data/user/0/host/cache/private.png"))?.coverUrl)
    }

    private fun songs() = listOf(
        SongItem(1, "Bili song", "Artist", "bilibili", 0, 120_000,
            "https://i0.hdslb.com/bfs/archive/cover.jpg@192w_108h_1c.webp",
            channelId = "bilibili", audioId = "1", subAudioId = "2"),
        SongItem(2, "YouTube song", "Artist", "Album", 0, 120_000,
            "https://lh3.googleusercontent.com/abc123=w226-h226-l90-rj",
            channelId = "youtubeMusic", audioId = "OvLE3VQ18UY")
    )
}
