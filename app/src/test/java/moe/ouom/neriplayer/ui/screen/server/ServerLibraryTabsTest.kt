package moe.ouom.neriplayer.ui.screen.server

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-w360dp-h780dp-xhdpi")
class ServerLibraryTabsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `every category is visible and selectable on a narrow phone in both styles`() {
        var style by mutableStateOf(UiStyle.Material)
        var selected by mutableStateOf(ServerLibraryCategory.ALBUMS)
        compose.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "0061A4", uiStyle = style) {
                // 与页面左右各 20dp 的留白一致
                Box(Modifier.width(320.dp)) { ServerLibraryTabs(selected) { selected = it } }
            }
        }
        for (next in UiStyle.entries) {
            style = next
            compose.waitForIdle()
            listOf("专辑", "单曲", "歌手", "歌单", "喜欢", "流派").zip(ServerLibraryCategory.tabs).forEach { (label, category) ->
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
                compose.waitForIdle()
                assertEquals(category, selected)
            }
        }
    }

    @Test fun `each category has its own label and search hint`() {
        assertEquals(ServerLibraryCategory.tabs.size,
            ServerLibraryCategory.tabs.map(::serverLibraryCategoryLabel).distinct().size)
        assertEquals(serverLibrarySearchHint(ServerLibraryCategory.SONGS), serverLibrarySearchHint(ServerLibraryCategory.FAVORITES))
        assertEquals(6, ServerLibraryCategory.entries.map(::serverLibrarySearchHint).distinct().size)
    }

    @Test fun `favorite albums and artists stay on the favorites tab`() {
        ServerLibraryCategory.favorites.forEach { type ->
            assertEquals(ServerLibraryCategory.FAVORITES, type.tab)
            assertEquals(serverLibraryCategoryLabel(ServerLibraryCategory.FAVORITES), serverLibraryCategoryLabel(type))
        }
        assertEquals(ServerLibraryCategory.entries.toSet(), (ServerLibraryCategory.tabs + ServerLibraryCategory.favorites).toSet())
    }
}
