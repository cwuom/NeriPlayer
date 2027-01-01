package moe.ouom.neriplayer.ui.screen.tab.settings.component.download

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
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
class AskDownloadQualitySettingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val repository = SettingsRepository(application)
    private val schema = AutoSettingsSchema.download

    /** 模组的音质那几行要从这里取模组 */
    @Before
    fun prepareMods() {
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }

    @Before
    @After
    fun reset() = runBlocking {
        repository.setSetting(schema.downloadAskAudioQuality, false)
        repository.setSetting(schema.downloadFollowPlaybackAudioQuality, false)
    }

    @Test
    fun `the stored download quality is hidden while every download asks`() {
        composeRule.setContent { MaterialTheme { SettingsDownloadQualityContent() } }
        composeRule.waitUntil(TIMEOUT_MS) { STORED_QUALITY.all { count(it) == 1 } }

        composeRule.onNodeWithText(text(ASK)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { STORED_QUALITY.all { count(it) == 0 } }
        assertEquals(true, asks())
        assertEquals("the choice is kept for later", false, followsPlayback())

        composeRule.onNodeWithText(text(ASK)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { STORED_QUALITY.all { count(it) == 1 } }
        assertEquals(false, asks())
    }

    private fun count(id: Int): Int = composeRule.onAllNodesWithText(text(id)).fetchSemanticsNodes().size

    private fun asks(): Boolean = runBlocking { repository.settingFlow(schema.downloadAskAudioQuality).first() }

    private fun followsPlayback(): Boolean = runBlocking { repository.settingFlow(schema.downloadFollowPlaybackAudioQuality).first() }

    private fun text(id: Int): String = application.getString(id)

    private companion object {
        const val TIMEOUT_MS = 5_000L
        val ASK = CoreCommonR.string.settings_download_ask_audio_quality
        val STORED_QUALITY = listOf(
            CoreCommonR.string.settings_download_follow_playback_audio_quality,
            CoreCommonR.string.settings_download_netease_audio_quality,
            CoreCommonR.string.settings_download_youtube_audio_quality,
            CoreCommonR.string.settings_download_bili_audio_quality
        )
    }
}
