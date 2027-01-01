package moe.ouom.neriplayer.ui.dialog

import android.graphics.Bitmap
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.activity.MainActivity
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.quality.DownloadQualityQuestions
import moe.ouom.neriplayer.core.startup.debug.DebugBuildWarningRepository
import moe.ouom.neriplayer.core.startup.debug.debugBuildWarningDataStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.PreviewThemePromptRepository
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.testutil.MediaBrowserIsolationRule
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.grantRuntimePermissions
import moe.ouom.neriplayer.testutil.performNativeClick
import moe.ouom.neriplayer.testutil.playbackRuntimePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** 从真正的主界面走一遍：弹窗要能越过启动时的各种提示显示出来，取消以后什么都不留下 */
@RunWith(AndroidJUnit4::class)
class MainActivityDownloadQualityTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aDownloadAsksForTheQualityInTheRunningApp() {
        assumeComposeHostAvailable()
        val settings = SettingsRepository(context)
        val preferences = runBlocking { context.dataStore.data.first() }
        val debugWarning = runBlocking { context.debugBuildWarningDataStore.data.first() }
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            runBlocking {
                DebugBuildWarningRepository(context).acknowledge()
                settings.setDisclaimerAccepted(true)
                settings.setStartupOnboardingCompleted(true)
                settings.setDefaultStartDestination(Destinations.Explore.route)
                settings.setUsbExclusivePlayback(false)
                settings.setSetting(AutoSettingsSchema.download.downloadAskAudioQuality, true)
                PreviewThemePromptRepository(context).answer(enable = false)
            }
            grantRuntimePermissions(*playbackRuntimePermissions())
            scenario = ActivityScenario.launch(MainActivity::class.java)
            val localized = LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context))
            await(localized.getString(AppR.string.nav_explore), shown = true)
            val tasks = GlobalDownloadManager.downloadTasks.value
            val title = localized.getString(CoreCommonR.string.download_quality_title)

            listOf(1, 3).forEach { count ->
                val songs = List(count, ::song)
                if (count == 1) GlobalDownloadManager.startDownload(context, songs.single())
                else GlobalDownloadManager.startBatchDownload(context, songs)
                await(title, shown = true)
                capture("quality-$count")
                composeRule.onNode(hasText(localized.getString(CoreCommonR.string.action_cancel)) and hasClickAction())
                    .performNativeClick()
                await(title, shown = false)
                assertTrue(DownloadQualityQuestions.requests.value.isEmpty())
                assertEquals(tasks, GlobalDownloadManager.downloadTasks.value)
            }
        } finally {
            DownloadQualityQuestions.requests.value.forEach(DownloadQualityQuestions::dismiss)
            scenario?.close()
            runBlocking {
                context.dataStore.updateData { preferences }
                context.debugBuildWarningDataStore.updateData { debugWarning }
            }
        }
    }

    private fun song(index: Int) = SongItem(
        id = 91_100L + index, name = "Synthetic song $index", artist = "androidTest", album = "Netease",
        albumId = 0L, durationMs = 218_000L, coverUrl = null
    )

    private fun await(text: String, shown: Boolean) = composeRule.waitUntil(30_000L) {
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() == shown
    }

    private fun capture(name: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("capturePrefix") ?: return
        composeRule.mainClock.advanceTimeBy(700L)
        composeRule.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.waitForIdle(500L, 5_000L)
        val bitmap = checkNotNull(automation.takeScreenshot())
        File(checkNotNull(context.getExternalFilesDir(null)), "$prefix-$name.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }

    private companion object {
        @ClassRule
        @JvmField
        val mediaBrowserIsolation: TestRule = MediaBrowserIsolationRule()
    }
}
