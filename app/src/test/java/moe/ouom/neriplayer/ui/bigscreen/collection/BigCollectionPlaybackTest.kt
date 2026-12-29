package moe.ouom.neriplayer.ui.bigscreen.collection

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playlist.PlaylistLoadFailure
import moe.ouom.neriplayer.ui.car.CarTestEnvironment
import moe.ouom.neriplayer.ui.car.carSong
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.playlist.YouTubeMusicPlaylistDetailUiState
import moe.ouom.neriplayer.ui.viewmodel.playlist.YouTubeMusicPlaylistDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class BigCollectionPlaybackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val environment = CarTestEnvironment()
    private val songs = List(200) { carSong(it.toLong()) }
    private val first = songs.take(100)
    private val youtube = MutableStateFlow(YouTubeMusicPlaylistDetailUiState(tracks = first))
    private var programs by mutableStateOf(PodcastListState(first, hasMore = true))
    private var key by mutableStateOf<String?>("first")
    private var nearEnd by mutableStateOf(false)
    private var requests = 0
    private var retries = 0
    private var failRetryImmediately = false
    private var shuffleIndex: (IntRange) -> Int = { it.last }
    private lateinit var playback: BigCollectionPlayback

    @Before
    fun show() = rule.setContent {
        val id = key ?: return@setContent
        if (id == "youtube") {
            val collection = BigCollection.YouTube(YouTubeMusicPlaylist("VL41", "41", "Playlist", "", "", first.size))
            viewModel<YouTubeMusicPlaylistDetailViewModel>(factory = viewModelFactory {
                initializer {
                    mock(YouTubeMusicPlaylistDetailViewModel::class.java).also { `when`(it.uiState).thenReturn(youtube) }
                }
            })
            playback = rememberCollectionPlayback(
                collection, rememberBigCollection(collection, offlineMode = false), environment.screen, nearEnd = { false }
            )
            return@setContent
        }
        val content = BigCollectionContent(programs.items, loading = programs.loading, error = programs.error, total = songs.size)
        val more = bigPodcastMore(programs, false, {
            requests++
            programs = programs.copy(loading = true)
        }, {
            retries++
            val previous = programs
            programs = programs.copy(loading = true, error = null)
            if (failRetryImmediately) programs = previous
        })
        playback = rememberCollectionPlayback(
            BigCollection.Songs(id, id, programs.items), BigCollectionSource(content, more = more),
            environment.screen, nearEnd = { nearEnd }, startIndex = { songs, shuffled -> if (shuffled) shuffleIndex(songs.indices) else 0 }
        )
    }

    @After
    fun restoreShuffle() = PlayerManager.setShuffle(false)

    private fun change(action: () -> Unit) {
        rule.runOnIdle(action)
        rule.waitForIdle()
    }

    private fun finish() = change { programs = PodcastListState(songs) }

    @Test
    fun youtubePreviewWithNoLargerTotalWaitsForTheFullQueue() {
        change { key = "youtube" }
        change { playback.playAll(false) }
        verifyNoInteractions(environment.playback)
        change { youtube.value = youtube.value.copy(tracks = songs, loading = false, allTracksLoaded = true) }
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 0, null)
        verifyNoMoreInteractions(environment.playback)
    }

    @Test
    fun youtubePreviewFallsBackOnFailureOrTimeout() {
        change { key = "youtube" }
        change { playback.playAll(false) }
        verifyNoInteractions(environment.playback)
        change { youtube.value = youtube.value.copy(loading = false, error = PlaylistLoadFailure.Network) }
        verify(environment.playback).playSongsAndOpenNowPlaying(first, 0, null)
        change { youtube.value = YouTubeMusicPlaylistDetailUiState(tracks = first) }
        change { playback.playAll(false) }
        verifyNoMoreInteractions(environment.playback)
        rule.mainClock.advanceTimeBy(9_000)
        rule.waitForIdle()
        verify(environment.playback, times(2)).playSongsAndOpenNowPlaying(first, 0, null)
        change { youtube.value = youtube.value.copy(tracks = songs, loading = false, allTracksLoaded = true) }
        verifyNoMoreInteractions(environment.playback)
    }

    @Test
    fun playAllWithoutScrollingWaitsForBothPages() {
        change { playback.playAll(false) }
        change { playback.playAll(false) }
        assertEquals(1, requests)
        verifyNoInteractions(environment.playback)
        finish()
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 0, null)
        verifyNoMoreInteractions(environment.playback)
    }

    @Test
    fun shuffleCanStartOnTheLastSongWithoutScrolling() {
        change { playback.playAll(true) }
        verifyNoInteractions(environment.playback)
        assertEquals(1, requests)
        finish()
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 199, null)
    }

    @Test
    fun aFailedPagePlaysOnceAndTheNextClickRetries() {
        change { playback.playAll(false) }
        change { programs = PodcastListState(first, error = UiText.Literal("offline")) }
        verify(environment.playback).playSongsAndOpenNowPlaying(first, 0, null)
        assertEquals(0, retries)
        change { playback.playAll(true) }
        assertEquals(1, retries)
        finish()
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 199, null)
        verifyNoMoreInteractions(environment.playback)
    }

    @Test
    fun aRetryThatFailsBeforeRecompositionFallsBackAndCanBeRetriedAgain() {
        change { playback.playAll(false) }
        change { programs = PodcastListState(first, error = UiText.Literal("offline")) }
        verify(environment.playback).playSongsAndOpenNowPlaying(first, 0, null)
        failRetryImmediately = true
        change { playback.playAll(true) }
        assertEquals(1, retries)
        verify(environment.playback).playSongsAndOpenNowPlaying(first, 99, null)
        failRetryImmediately = false
        change { playback.playAll(false) }
        assertEquals(2, retries)
        finish()
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 0, null)
        verifyNoMoreInteractions(environment.playback)
    }

    @Test
    fun timeoutPlaysOnlyTheAvailableSongsAndIgnoresLatePages() {
        change { playback.playAll(true) }
        rule.mainClock.advanceTimeBy(9_000)
        rule.waitForIdle()
        verify(environment.playback).playSongsAndOpenNowPlaying(first, 99, null)
        finish()
        verifyNoMoreInteractions(environment.playback)
    }

    @Test
    fun scrollingAndPlayAllShareOneRequestAndATrackClickTakesPrecedence() {
        change { nearEnd = true }
        change { playback.playAll(false) }
        assertEquals(1, requests)
        change { playback.playSong(3) }
        verify(environment.playback).playSongsAndOpenNowPlaying(first, 3, null)
        finish()
        verifyNoMoreInteractions(environment.playback)
    }

    @Test
    fun localPlayerControlsSupersedeWaitingPlaybackWithoutAnotherScreenRequest() {
        val controls = listOf<() -> Unit>(
            { PlayerManager.togglePlayPause() }, { PlayerManager.pause() },
            { PlayerManager.play() }, { PlayerManager.togglePlayPauseWithoutFade() },
            { PlayerManager.previous() }, { PlayerManager.next() }, { PlayerManager.playFromQueue(1) },
            // 车机媒体浏览器、系统语音和模组选歌直接换队列
            { PlayerManager.playPlaylist(emptyList(), 0) }, { PlayerManager.playLocalPlaylist(1L, emptyList(), 0) }
        )
        for (control in controls) {
            change { programs = PodcastListState(first, hasMore = true) }
            change { playback.playAll(true) }
            change {
                control()
                programs = PodcastListState(songs)
            }
            verifyNoInteractions(environment.playback)
        }
    }

    @Test
    fun aShuffleModeChosenWhileWaitingWinsOverTheRequestedOne() {
        for (requested in listOf(false, true)) {
            change { programs = PodcastListState(first, hasMore = true) }
            change { playback.playAll(requested) }
            // 车机的模式键一次换一种，绕一圈可能又回到按下播放时的样子
            change { PlayerManager.setShuffle(requested) }
            change { PlayerManager.setShuffle(!requested) }
            finish()
            assertEquals(!requested, PlayerManager.shuffleChoice?.enabled)
        }
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 0, null)
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 199, null)
    }

    @Test
    fun theRequestedShuffleModeIsUsedWhenNothingElseWasChosen() {
        for (requested in listOf(true, false)) {
            change { PlayerManager.setShuffle(!requested) }
            change { programs = PodcastListState(first, hasMore = true) }
            change { playback.playAll(requested) }
            // 一起听的同步不是用户选的
            change { PlayerManager.setShuffle(!requested, PlaybackCommandSource.REMOTE_SYNC) }
            finish()
            assertEquals(requested, PlayerManager.shuffleChoice?.enabled)
        }
    }

    @Test
    fun aControlWhileChoosingTheFirstSongPreventsQueueSubmission() {
        change { playback.playAll(true) }
        shuffleIndex = {
            PlayerManager.pause()
            it.last
        }
        finish()
        verifyNoInteractions(environment.playback)
    }

    @Test
    fun aPauseBeforeTimeoutAllowsAnotherPlayAllWithTheSameMode() {
        change { playback.playAll(false) }
        change { PlayerManager.pause() }
        rule.mainClock.advanceTimeBy(9_000)
        rule.waitForIdle()
        verifyNoInteractions(environment.playback)
        change { playback.playAll(false) }
        finish()
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 0, null)
    }

    @Test
    fun anotherPlaybackRequestSupersedesAnUnfinishedQueue() {
        change { playback.playAll(false) }
        change { environment.screen.requestPlay() }
        finish()
        verifyNoInteractions(environment.playback)
    }

    @Test
    fun switchingOrLeavingThePageCancelsPendingPlayback() {
        change { playback.playAll(false) }
        change { key = "second" }
        finish()
        verifyNoInteractions(environment.playback)
        change { programs = PodcastListState(first, hasMore = true) }
        change { playback.playAll(true) }
        change { key = null }
        rule.mainClock.advanceTimeBy(9_000)
        finish()
        verifyNoInteractions(environment.playback)
    }
}
