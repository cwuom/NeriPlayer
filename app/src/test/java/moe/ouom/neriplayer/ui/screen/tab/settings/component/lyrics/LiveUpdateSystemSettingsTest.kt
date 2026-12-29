package moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LiveUpdateSystemSettingsTest {
    private val asked = mutableListOf<String?>()

    /** 按厂商系统的样子拒绝打开 [refused] 里的页面 */
    private fun phoneRefusing(refused: Map<String, RuntimeException>) =
        object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) {
                asked += intent.action
                refused[intent.action]?.let { throw it }
            }
        }

    @Test
    fun `the page of the blocked channel opens directly`() {
        openLiveUpdateSystemSettings(phoneRefusing(emptyMap()), LiveUpdateSetupStatus.ChannelBlocked)

        assertEquals(listOf<String?>(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS), asked)
    }

    @Test
    fun `a page the system does not have or keeps to itself falls back to the notification settings`() {
        for (refusal in listOf(ActivityNotFoundException(), SecurityException("not exported"))) {
            asked.clear()

            openLiveUpdateSystemSettings(
                phoneRefusing(mapOf(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS to refusal)),
                LiveUpdateSetupStatus.PromotionDisabled,
            )

            assertEquals(
                listOf<String?>(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                asked,
            )
        }
    }
}
