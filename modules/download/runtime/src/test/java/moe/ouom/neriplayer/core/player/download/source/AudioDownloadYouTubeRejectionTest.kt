package moe.ouom.neriplayer.core.player.download.source

import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.youtube.repository.YouTubeMusicPlaybackRepository
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class AudioDownloadYouTubeRejectionTest {
    private var previousHosts: DownloadHostBindings? = null
    private val sources = mock(DownloadSourceServices::class.java)
    private val playbackRepository = mock(YouTubeMusicPlaybackRepository::class.java)
    private val downloadRepository = mock(YouTubeMusicPlaybackRepository::class.java)
    private val rejectedUrl =
        "https://rr1---sn.googlevideo.com/videoplayback?id=demo&c=WEB_REMIX&pot=bad-token"

    @Before
    fun installHosts() {
        `when`(sources.youtubeMusicPlaybackRepository).thenReturn(playbackRepository)
        `when`(sources.youtubeMusicDownloadPlaybackRepository).thenReturn(downloadRepository)
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
            mock(DownloadEnvironment::class.java), sources, mock(DownloadLyricServices::class.java),
            mock(DownloadCredentials::class.java), mock(DownloadedPlaybackHost::class.java)))
    }

    @After
    fun restoreHosts() { DownloadHosts.replaceForTest(previousHosts) }

    @Test
    fun `a rejected YouTube source is reported to both repositories that may have handed it out`() {
        val song = song(mediaUri = "https://music.youtube.com/watch?v=demoVideo")

        assertTrue(AudioDownloadSourceResolver.reportRejectedYouTubeMusicSource(song, rejectedUrl))

        // 共享在途解析走播放那个 repository, 刷新解析走下载那个, 两边的缓存和 pot 都得丢
        verify(playbackRepository).reportRejectedStream("demoVideo", rejectedUrl)
        verify(downloadRepository).reportRejectedStream("demoVideo", rejectedUrl)
    }

    @Test
    fun `a song without a YouTube video id reports nothing`() {
        assertFalse(AudioDownloadSourceResolver.reportRejectedYouTubeMusicSource(song(mediaUri = null), rejectedUrl))

        verify(sources, never()).youtubeMusicPlaybackRepository
        verifyNoInteractions(playbackRepository, downloadRepository)
    }

    @Test
    fun `the first reported 403 keeps direct streams while a repeat or unknown source falls back to HLS`() {
        // 第一次只让被拒的 client 往后排, 不需要 token 的直链还能用
        assertFalse(
            AudioDownloadTransferPolicy.shouldAvoidYouTubeDirectAfterForbidden(
                rejectionReported = true,
                rejectedBefore = false
            )
        )
        assertTrue(
            AudioDownloadTransferPolicy.shouldAvoidYouTubeDirectAfterForbidden(
                rejectionReported = true,
                rejectedBefore = true
            )
        )
        // 不知道是哪条流被拒时没法换 client, 只能退到 HLS
        assertTrue(
            AudioDownloadTransferPolicy.shouldAvoidYouTubeDirectAfterForbidden(
                rejectionReported = false,
                rejectedBefore = false
            )
        )
    }

    private fun song(mediaUri: String?) = SongItem(
        id = 1L,
        name = "Song",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 60_000L,
        coverUrl = null,
        mediaUri = mediaUri
    )
}
