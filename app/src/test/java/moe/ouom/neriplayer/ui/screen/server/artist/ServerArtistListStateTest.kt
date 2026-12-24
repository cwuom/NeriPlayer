package moe.ouom.neriplayer.ui.screen.server.artist

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class ServerArtistListStateTest {
    @get:Rule
    val rule = createComposeRule()

    private val albums = (1..20).map { "album:$it" }
    private val complete = listOf("artist-about") + albums + (1..20).map { "artist:$it" }
    private var rows by mutableStateOf(albums)

    private fun show(state: ServerArtistListState) = rule.setContent {
        LaunchedEffect(state) { state.cancelRestoreOnDrag() }
        LaunchedEffect(state, rows) { state.restorePosition(rows) }
        LazyColumn(Modifier.fillMaxWidth().height(200.dp).testTag("list"), state.listState) {
            items(rows, key = { it }) { Box(Modifier.fillMaxWidth().height(50.dp)) }
        }
    }

    private fun firstRow(state: ServerArtistListState) = rule.runOnIdle { rows[state.listState.firstVisibleItemIndex] }

    @Test
    fun aRowThatArrivesLateIsStillFound() {
        val state = ServerArtistListState(ServerArtistListPosition(25, 0, "artist:5"))
        show(state)
        rule.runOnIdle { assertEquals("artist:5", state.savedPosition().itemKey) }

        rule.runOnIdle { rows = complete }
        assertEquals("artist:5", firstRow(state))

        // 已经对准，之后的变化不再移动列表
        rule.runOnIdle { rows = complete - "album:1" }
        assertEquals("artist:5", firstRow(state))
    }

    @Test
    fun aListTheUserHasScrolledStaysWhereItIs() {
        val state = ServerArtistListState(ServerArtistListPosition(25, 0, "artist:5"))
        show(state)
        rule.onNodeWithTag("list").performTouchInput { swipeDown() }
        val before = firstRow(state)

        rule.runOnIdle { rows = complete }

        assertTrue(before.startsWith("album:"))
        assertEquals(before, firstRow(state))
    }
}
