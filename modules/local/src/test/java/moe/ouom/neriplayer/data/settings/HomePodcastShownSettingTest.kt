package moe.ouom.neriplayer.data.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HomePodcastShownSettingTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `home shows podcasts only while they are on and their section is on`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val settings = SettingsRepository(context)
            for (enabled in listOf(true, false)) for (section in listOf(true, false)) {
                settings.setNeteasePodcastEnabled(enabled)
                settings.setHomeCardPodcast(section)
                assertEquals("on=$enabled section=$section", enabled && section, settings.homePodcastShownFlow.first())
            }
        }
    }
}
