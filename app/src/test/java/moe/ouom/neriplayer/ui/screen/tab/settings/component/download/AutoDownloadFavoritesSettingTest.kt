package moe.ouom.neriplayer.ui.screen.tab.settings.component.download

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp")
class AutoDownloadFavoritesSettingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val repository = SettingsRepository(application)
    private val setting = AutoSettingsSchema.download.autoDownloadFavoritesEnabled
    private val downloads = mutableListOf<List<Long>>()

    @Before
    @After
    fun turnOff() = runBlocking { repository.setSetting(setting, false) }

    @Test
    fun `turning it on offers to download the songs already in the list`() {
        setContent(existing = listOf(song(1L), song(2L)))

        toggle()
        waitForDialog()
        composeRule.onNodeWithText(existingMessage(2)).assertExists()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_auto_download_favorites_existing_confirm)).performClick()

        waitForDialogClosed()
        assertEquals(listOf(listOf(1L, 2L)), downloads)
        assertEquals(true, enabled())
    }

    @Test
    fun `skipping the existing songs keeps the setting on`() {
        setContent(existing = listOf(song(1L)))

        toggle()
        waitForDialog()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_auto_download_favorites_existing_skip)).performClick()

        waitForDialogClosed()
        assertEquals(emptyList<List<Long>>(), downloads)
        assertEquals(true, enabled())
    }

    @Test
    fun `nothing is asked when every favorite is already downloaded or when turning it off`() {
        var loads = 0
        setContent(existing = emptyList(), onLoad = { loads++ })

        toggle()
        composeRule.waitUntil(TIMEOUT_MS) { loads == 1 && enabled() }
        composeRule.onAllNodesWithText(text(DIALOG_TITLE)).fetchSemanticsNodes().let { assertEquals(0, it.size) }

        toggle()
        composeRule.waitUntil(TIMEOUT_MS) { !enabled() }
        composeRule.waitForIdle()
        assertEquals(1, loads)
        assertEquals(emptyList<List<Long>>(), downloads)
    }

    @Test
    fun `it says why nothing is downloaded while the phone is short of space`() {
        var short by mutableStateOf(false)
        composeRule.setContent { MaterialTheme { AutoDownloadFavoritesStatus(short) } }
        val paused = application.getString(CoreCommonR.string.download_automatic_paused_space, 32)

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_auto_download_favorites_desc)).assertExists()
        composeRule.onNodeWithText(paused).assertDoesNotExist()
        composeRule.runOnIdle { short = true }
        composeRule.onNodeWithText(paused).assertExists()
    }

    private fun setContent(existing: List<SongItem>, onLoad: () -> Unit = {}) {
        composeRule.setContent {
            MaterialTheme {
                AutoDownloadFavoritesSetting(
                    loadExisting = {
                        onLoad()
                        existing
                    },
                    download = { _, songs -> downloads += songs.map { it.id } }
                )
            }
        }
    }

    private fun toggle() {
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_auto_download_favorites)).performClick()
    }

    private fun waitForDialog() = composeRule.waitUntil(TIMEOUT_MS) { dialogCount() == 1 }

    private fun waitForDialogClosed() = composeRule.waitUntil(TIMEOUT_MS) { dialogCount() == 0 }

    private fun dialogCount() = composeRule.onAllNodesWithText(text(DIALOG_TITLE)).fetchSemanticsNodes().size

    private fun enabled(): Boolean = runBlocking { repository.settingFlow(setting).first() }

    private fun existingMessage(count: Int): String = application.resources.getQuantityString(
        CoreCommonR.plurals.settings_auto_download_favorites_existing_message, count, count
    )

    private fun text(id: Int): String = application.getString(id)

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "netease",
        albumId = 0L,
        durationMs = 1_000L,
        coverUrl = null
    )

    private companion object {
        const val TIMEOUT_MS = 5_000L
        val DIALOG_TITLE = CoreCommonR.string.settings_auto_download_favorites_existing_title
    }
}
