package moe.ouom.neriplayer.ui.car.drive

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.home.BigQuickPlay
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryItem
import moe.ouom.neriplayer.ui.car.CarTestEnvironment
import moe.ouom.neriplayer.ui.car.CarTestScreen
import moe.ouom.neriplayer.ui.car.carSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class CarDrivePageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val environment = CarTestEnvironment()
    private val songs = listOf(carSong(1), carSong(2))
    private val album = BigLibraryItem(BigCollection.Songs("album", "First album", songs), null)
    private val empty = BigLibraryItem(BigCollection.Songs("empty", "Empty album", emptyList()), null)

    private fun text(id: Int) = rule.activity.getString(id)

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

    private fun showTiles() = rule.setContent {
        CarTestScreen(IntSize(960, 540), environment) {
            val starting = remember { CarStarting() }
            starting.Load()
            CarDriveTiles({}, BigQuickPlay(AppR.string.tv_shuffle_local, songs), listOf(album, empty), starting, showEmpty = false)
        }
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
        var question by mutableStateOf(CarVoiceQuestion("song"))
        var answer = CarVoiceAnswer()
        rule.setContent {
            CarTestScreen(IntSize(960, 540), environment) { answer = rememberCarVoiceAnswer(question) { _, words -> if (words == "song") songs else emptyList() } }
        }
        rule.waitUntil(5_000) { answer.songs == songs }
        settle()
        verify(environment.playback, times(1)).playSongsAndOpenNowPlaying(songs, 0, null)
        rule.runOnIdle { question = CarVoiceQuestion("song") }
        rule.waitUntil(5_000) { answer.songs == songs }
        settle()
        verify(environment.playback, times(2)).playSongsAndOpenNowPlaying(songs, 0, null)
    }

    @Test
    fun nothingIsSearchedOnlineWhileOffline() {
        environment.screen.offlineMode = true
        val question = CarVoiceQuestion("x")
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
