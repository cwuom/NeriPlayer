package moe.ouom.neriplayer.ui.navigation.miniplayer

import android.app.Application
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.mod.page.ModPageOption
import moe.ouom.neriplayer.ui.screen.mod.page.PageTabRow
import moe.ouom.neriplayer.ui.screen.tab.explore.NeteaseBrowseState
import moe.ouom.neriplayer.ui.screen.tab.explore.NeteaseDefaultContent
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 页面里自己换了一份列表，导航没有变化，也要把收起的卡片找回来 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h800dp-mdpi")
class MiniPlayerRevealOnInnerPagesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var reveals = 0

    @Test
    fun choosingAnotherPlaylistTagInExploreRevealsTheCard() {
        var tag by mutableStateOf("all")
        show {
            NeteaseDefaultContent(
                gridState = rememberLazyGridState(),
                browse = NeteaseBrowseState(tag, emptyList(), loading = false, error = null),
                tagKeys = listOf("all", "jazz"), tagLabels = listOf("All", "Jazz"), favoriteKeys = emptySet(),
                onTagSelected = { tag = it }, onPlay = {}, onShowSnackbar = {},
                tagChipSelectedAlpha = 1f, tagChipUnselectedAlpha = 1f, tagChipBorderAlpha = 1f
            )
        }
        assertRevealedBy("Jazz")
    }

    @Test
    fun choosingAnotherTabOfAModPageRevealsTheCard() {
        var selected by mutableIntStateOf(0)
        show { PageTabRow(listOf(ModPageOption(JsonPrimitive("1"), "Songs"), ModPageOption(JsonPrimitive("2"), "Albums")), selected) { selected = it } }
        assertRevealedBy("Albums")
    }

    private fun show(content: @Composable () -> Unit) = composeRule.setContent {
        NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "0061A4", uiStyle = UiStyle.Material) {
            CompositionLocalProvider(LocalMiniPlayerScrollReveal provides { reveals++ }, content = content)
        }
    }

    private fun assertRevealedBy(label: String) {
        composeRule.runOnIdle { assertEquals(0, reveals) }
        composeRule.onNodeWithText(label).performClick()
        composeRule.runOnIdle { assertEquals(1, reveals) }
    }
}
