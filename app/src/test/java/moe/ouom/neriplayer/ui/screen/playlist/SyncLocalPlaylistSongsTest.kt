package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [28], application = Application::class)
class SyncLocalPlaylistSongsTest {
    @get:Rule val composeRule = createComposeRule()

    private var saved by mutableStateOf(songs(1, 2, 3))
    private val shown = mutableStateListOf<SongItem>().apply { addAll(songs(1, 2, 3)) }
    private val change = LocalPlaylistPendingChange()

    @Before
    fun openPage() {
        composeRule.setContent { SyncLocalPlaylistSongs(saved, { saved }, change, shown) {} }
    }

    /** 第二次写的顺序和上一次一模一样，页面以前认不出它也写完了，之后就再也不跟着歌单变 */
    @Test
    fun `dragging a song to the same place again works after the first drag could not be saved`() {
        repeat(2) {
            val order = dragFirstSongToTheEnd()
            composeRule.runOnIdle {
                assertEquals("the drag stays visible while it is being saved", songs(2, 3, 1), shown.toList())
                change.orderWritten(order)
            }
            composeRule.runOnIdle { assertEquals("nothing was saved", songs(1, 2, 3), shown.toList()) }
        }

        composeRule.runOnIdle { saved = songs(1, 2, 3, 4) }
        composeRule.runOnIdle { assertEquals("songs added later show up", songs(1, 2, 3, 4), shown.toList()) }
    }

    @Test
    fun `the result of an earlier drag to the same order does not end the wait for the later one`() {
        val first = dragFirstSongToTheEnd()
        lateinit var second: List<SongIdentity>
        composeRule.runOnIdle {
            second = shown.map { it.identity() }
            change.wanted = second
            change.orderWritten(first)
        }
        composeRule.runOnIdle {
            assertEquals(songs(2, 3, 1), shown.toList())
            change.orderWritten(second)
        }
        composeRule.runOnIdle {
            assertEquals(songs(1, 2, 3), shown.toList())
            assertFalse(change.blocksSync)
        }
    }

    private fun dragFirstSongToTheEnd(): List<SongIdentity> = composeRule.runOnIdle {
        change.blocksSync = true
        shown.add(shown.removeAt(0))
        shown.map { it.identity() }.also { change.wanted = it }
    }

    private fun songs(vararg ids: Long) = ids.map { SongItem(it, "Song $it", "Artist", "Album", 1L, 0L, null) }
}
