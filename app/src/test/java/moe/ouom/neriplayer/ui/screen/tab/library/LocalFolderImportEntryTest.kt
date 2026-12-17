package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import android.content.Context
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.library.LocalTagIndexProgress
import moe.ouom.neriplayer.ui.screen.local.LocalFolderImportActions
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LocalFolderImportEntryTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val addFolder = context.getString(CoreCommonR.string.local_playlist_scan_folder)
    private val scanDevice = context.getString(CoreCommonR.string.local_playlist_scan_global)
    private val actions = mutableListOf<String>()

    private fun state(category: Int = LOCAL_CATEGORY_FOLDER, searching: Boolean = false) = LocalLibraryBrowseState(
        category = category,
        albums = emptyList(),
        folders = emptyList(),
        searching = searching,
        indexProgress = LocalTagIndexProgress(),
        sortMode = LocalFolderSortModes.first(),
        sortModes = LocalFolderSortModes,
        onSortModeChange = {},
        importActions = if (category == LOCAL_CATEGORY_FOLDER) {
            LocalFolderImportActions(addFolder = { actions += "folder" }, scanDevice = { actions += "device" })
        } else {
            null
        }
    )

    @Test
    fun `an empty folder page offers both ways to add music`() {
        composeRule.setContent {
            MaterialTheme { LazyColumn { localLibraryBrowseItems(state(), columnCount = 2, offlineMode = false) } }
        }

        composeRule.onNodeWithText(addFolder).performClick()
        composeRule.onNodeWithText(scanDevice).performClick()

        assertEquals(listOf("folder", "device"), actions)
    }

    @Test
    fun `an empty search result does not offer to add music`() {
        composeRule.setContent {
            MaterialTheme {
                LazyColumn { localLibraryBrowseItems(state(searching = true), columnCount = 2, offlineMode = false) }
            }
        }

        composeRule.onNodeWithText(context.getString(AppR.string.local_library_search_empty)).assertExists()
        composeRule.onNodeWithText(addFolder).assertDoesNotExist()
    }

    @Test
    fun `the folder menu adds music and the album menu only sorts`() {
        composeRule.setContent { MaterialTheme { Header(state()) } }
        val menu = context.getString(AppR.string.local_library_folder_menu)

        composeRule.onNodeWithContentDescription(menu).performClick()
        composeRule.onNodeWithText(addFolder).performClick()
        composeRule.onNodeWithText(addFolder).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(menu).performClick()
        composeRule.onNodeWithText(scanDevice).performClick()

        assertEquals(listOf("folder", "device"), actions)
    }

    @Test
    fun `albums have no import entry`() {
        composeRule.setContent { MaterialTheme { Header(state(category = LOCAL_CATEGORY_ALBUM)) } }

        composeRule.onNodeWithContentDescription(context.getString(AppR.string.local_library_sort)).performClick()

        composeRule.onNodeWithText(addFolder).assertDoesNotExist()
    }

    @Composable
    private fun Header(state: LocalLibraryBrowseState) {
        LocalLibraryHeaderContent(
            selectedLocalCategory = state.category,
            selectionMode = false,
            searchQuery = "",
            onSearchQueryChange = {},
            artistSortMode = LocalArtistSortMode.entries.first(),
            onArtistSortModeChange = {},
            libraryBrowse = state,
            onCategorySelected = {}
        )
    }
}
