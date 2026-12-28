package moe.ouom.neriplayer.ui.car.drive

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionContent
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionSource
import moe.ouom.neriplayer.ui.bigscreen.collection.CollectionPlayRequest
import moe.ouom.neriplayer.ui.bigscreen.home.BigQuickPlay
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryItem
import moe.ouom.neriplayer.ui.car.CarTestEnvironment
import moe.ouom.neriplayer.ui.car.CarTestScreen
import moe.ouom.neriplayer.ui.car.carSong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class CarDrivePageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val environment = CarTestEnvironment()
    private val songs = listOf(carSong(1), carSong(2))

    /** 随机播放用的，只有一首，第几首就是确定的 */
    private val others = listOf(carSong(3))
    private val album = BigLibraryItem(BigCollection.Songs("album", "First album", songs), null)
    private val empty = BigLibraryItem(BigCollection.Songs("empty", "Empty album", emptyList()), null)

    private fun text(id: Int) = rule.activity.getString(id)

    /** 播放器是所有测试共用的，随机播放开着的话别的测试不知道从第几首开始 */
    @After
    fun turnShuffleOff() = PlayerManager.setShuffle(false)

    private fun settle(millis: Long = 1_000) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(millis)
        rule.waitForIdle()
    }

    /** 点一下就放，不进歌单页 */
    @Test
    fun aTilePlaysItsSongs() {
        showTiles()
        rule.onNodeWithText("First album").performClick()
        settle()
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 0, null)
        assertEquals("no page was opened", 0, environment.screen.navigator.depth)
    }

    @Test
    fun aListWithoutSongsOffersToTryAgain() {
        showTiles()
        rule.onNodeWithText("Empty album").performClick()
        settle(3_000)
        rule.onNodeWithText(text(CoreCommonR.string.action_retry), useUnmergedTree = true).assertExists()
        verifyNoInteractions(environment.playback)
    }

    private fun showTiles(starting: CarStarting = CarStarting(environment.screen)) = rule.setContent {
        CarTestScreen(IntSize(960, 540), environment) {
            starting.Load()
            CarDriveTiles({}, BigQuickPlay(AppR.string.tv_shuffle_local, others), listOf(album, empty), starting, showEmpty = false)
        }
    }

    /** 歌单还在取的时候按了随机播放，取完以后不能把随机播放的歌换掉 */
    @Test
    fun aSlowListDoesNotReplaceWhatWasChosenLater() {
        var arrived by mutableStateOf(false)
        val starting = CarStarting(environment.screen) {
            BigCollectionSource(if (arrived) BigCollectionContent(songs) else BigCollectionContent(loading = true))
        }
        showTiles(starting)
        rule.onNodeWithText("First album").performClick()
        settle()
        assertTrue(starting.busy(album))
        rule.onNodeWithText(text(AppR.string.tv_shuffle_local)).performClick()
        settle()
        assertFalse(starting.busy(album))
        verify(environment.playback).playSongsAndOpenNowPlaying(others, 0, null)
        rule.runOnIdle { arrived = true }
        settle(3_000)
        verifyNoMoreInteractions(environment.playback)

        PlayerManager.setShuffle(false)
        rule.onNodeWithText("First album").performClick()
        settle()
        verify(environment.playback).playSongsAndOpenNowPlaying(songs, 0, null)
    }

    @Test
    fun skippingATrackCancelsTheWaitingDriveTile() {
        var arrived by mutableStateOf(false)
        val starting = CarStarting(environment.screen) {
            BigCollectionSource(if (arrived) BigCollectionContent(songs) else BigCollectionContent(loading = true))
        }
        showTiles(starting)
        rule.onNodeWithText("First album").performClick()
        settle()
        assertTrue(starting.busy(album))
        rule.runOnIdle { PlayerManager.next() }
        settle()
        assertFalse(starting.busy(album))
        rule.runOnIdle { arrived = true }
        settle()
        verifyNoInteractions(environment.playback)
    }

    /** 等着的时候又点一次同一个歌单，不从头取，也不会放两遍 */
    @Test
    fun tappingAWaitingListAgainKeepsWaiting() {
        var arrived by mutableStateOf(false)
        val starting = CarStarting(environment.screen) {
            BigCollectionSource(if (arrived) BigCollectionContent(songs) else BigCollectionContent(loading = true))
        }
        showTiles(starting)
        repeat(2) {
            rule.onNodeWithText("First album").performClick()
            settle()
        }
        assertTrue(starting.busy(album))
        rule.runOnIdle { arrived = true }
        settle()
        verify(environment.playback, times(1)).playSongsAndOpenNowPlaying(songs, 0, null)
    }

    @Test
    fun thereIsNoWayOutWhileTheCarIsMoving() {
        val mode = CarDriveMode(chosen = true) {}
        rule.setContent {
            CarTestScreen(IntSize(960, 540), environment) { CarDriveHeader("Driving", onBack = null, onLeave = if (mode.locked) null else mode::leave) }
        }
        rule.onNodeWithText(text(AppR.string.car_drive_leave)).assertExists()
        rule.runOnIdle { mode.onDriving(driving = true, watched = true) }
        rule.onNodeWithText(text(AppR.string.car_drive_leave)).assertDoesNotExist()
    }

    /** 说一句话只自己放一次，再说一遍同样的话才重新放 */
    @Test
    fun spokenWordsPlayTheFirstMatchOnce() {
        var question by mutableStateOf(ask("song"))
        var answer = CarVoiceAnswer()
        rule.setContent {
            CarTestScreen(IntSize(960, 540), environment) { answer = rememberCarVoiceAnswer(question) { _, words -> if (words == "song") songs else emptyList() } }
        }
        rule.waitUntil(5_000) { answer.songs == songs }
        settle()
        verify(environment.playback, times(1)).playSongsAndOpenNowPlaying(songs, 0, null)
        rule.runOnIdle { question = ask("song") }
        rule.waitUntil(5_000) { answer.songs == songs }
        settle()
        verify(environment.playback, times(2)).playSongsAndOpenNowPlaying(songs, 0, null)
    }

    /** 语音还在找的时候按了随机播放，找到的只列出来 */
    @Test
    fun aSlowAnswerDoesNotReplaceWhatWasChosenLater() {
        answerAfter { environment.screen.play(others, 0) }
        verify(environment.playback).playSongsAndOpenNowPlaying(others, 0, null)
        verifyNoMoreInteractions(environment.playback)
    }

    /** 媒体键和模组换歌不经过界面 */
    @Test
    fun aSlowAnswerDoesNotReplaceASongChangedElsewhere() {
        answerAfter { PlayerManager.next() }
        verifyNoInteractions(environment.playback)
    }

    private fun answerAfter(action: () -> Unit) {
        val found = CountDownLatch(1)
        val question = ask("song")
        var answer = CarVoiceAnswer()
        rule.setContent {
            CarTestScreen(IntSize(960, 540), environment) {
                answer = rememberCarVoiceAnswer(question) { _, _ ->
                    found.await(10, TimeUnit.SECONDS)
                    songs
                }
            }
        }
        rule.runOnIdle(action)
        found.countDown()
        rule.waitUntil(5_000) { answer.songs == songs }
        settle()
    }

    private fun ask(words: String) = CarVoiceQuestion(words, CollectionPlayRequest(environment.screen))

    @Test
    fun nothingIsSearchedOnlineWhileOffline() {
        environment.screen.offlineMode = true
        val question = ask("x")
        var answer = CarVoiceAnswer(searching = true)
        rule.setContent { CarTestScreen(IntSize(960, 540), environment) { answer = rememberCarVoiceAnswer(question) { _, _ -> emptyList() } } }
        rule.waitUntil(5_000) { !answer.searching }
        assertEquals(CarVoiceAnswer(), answer)
        verifyNoInteractions(environment.playback)
    }

    @Test
    fun panelsDoNotOpenWhileDriving() {
        var driving by mutableStateOf(false)
        rule.setContent { CarDriveClosesPanels(driving, environment.panels) }
        rule.runOnIdle { environment.panels.show("Menu") {} }
        rule.runOnIdle { driving = true }
        rule.waitForIdle()
        rule.runOnIdle { assertNull(environment.panels.content) }
        rule.runOnIdle { environment.panels.show("Late answer") {} }
        rule.waitForIdle()
        rule.runOnIdle { assertNull(environment.panels.content) }
    }
}
