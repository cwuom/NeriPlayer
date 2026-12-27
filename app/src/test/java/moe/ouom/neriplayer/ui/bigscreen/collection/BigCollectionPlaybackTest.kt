package moe.ouom.neriplayer.ui.bigscreen.collection

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.ui.car.CarTestEnvironment
import moe.ouom.neriplayer.ui.car.carSong
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class BigCollectionPlaybackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val environment = CarTestEnvironment()
    private val songs = List(200) { carSong(it.toLong()) }
    private val first = songs.take(100)
    private var programs by mutableStateOf(PodcastListState(first, hasMore = true))
    private var key by mutableStateOf<String?>("first")
    private var nearEnd by mutableStateOf(false)
    private var requests = 0
    private var retries = 0
    private lateinit var playback: BigCollectionPlayback

    @Before
    fun show() = rule.setContent {
        val id = key ?: return@setContent
        val content = BigCollectionContent(programs.items, loading = programs.loading, error = programs.error, total = songs.size)
        val more = bigPodcastMore(programs, false, {
            requests++
            programs = programs.copy(loading = true)
        }, {
            retries++
            programs = programs.copy(loading = true, error = null)
        })
        playback = rememberCollectionPlayback(
            BigCollection.Songs(id, id, programs.items), BigCollectionSource(content, more = more),
            environment.screen, nearEnd = { nearEnd }, shuffleIndex = { it.last }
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
