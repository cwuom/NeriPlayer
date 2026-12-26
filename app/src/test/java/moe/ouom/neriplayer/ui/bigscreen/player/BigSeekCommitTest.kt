package moe.ouom.neriplayer.ui.bigscreen.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class BigSeekCommitTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var open by mutableStateOf(true)
    private var song by mutableStateOf("first")
    private lateinit var state: BigSeekState
    private val seeks = mutableListOf<Long>()

    @Before
    fun showBar() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            if (open) {
                val key = song
                state = remember(key) { BigSeekState() }
                BigSeekCommit(state, stillPlaying = { song == key }, seek = { seeks += it })
            }
        }
        rule.mainClock.advanceTimeByFrame()
    }

    private fun press() {
        change { state.move(5_000L, position = 60_000L, duration = 200_000L) }
    }

    /** 时钟是手动走的，改过的状态要自己通知一声才会重组 */
    private fun change(action: () -> Unit) {
        rule.runOnUiThread {
            action()
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(100)
    }

    @Test
    fun severalPressesBecomeOneJump() {
        press()
        press()
        assertEquals(emptyList<Long>(), seeks)
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(70_000L), seeks)
    }

    @Test
    fun closingThePlayerRightAfterThePressStillJumps() {
        press()
        change { open = false }
        assertEquals(listOf(65_000L), seeks)
    }

    @Test
    fun theNextSongDoesNotInheritTheJump() {
        press()
        change { song = "second" }
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(emptyList<Long>(), seeks)
    }
}
