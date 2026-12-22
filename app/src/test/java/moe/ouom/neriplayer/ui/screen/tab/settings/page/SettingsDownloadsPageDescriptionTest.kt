package moe.ouom.neriplayer.ui.screen.tab.settings.page

import android.app.Application
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsDownloadsPageDescriptionTest {

    @Test
    fun downloadDirectoryAndFileNameSettingsLiveOnDownloadsPage() {
        listOf(
            "download_directory_uri",
            "download_file_name_template"
        ).forEach { key ->
            val setting = AutoSettingsMetadata.settings.first { it.keyName == key }
            assertEquals(key, SettingsPage.Downloads, setting.settingsPage())
        }
    }

    // #725：副标题说的内容必须就在那一页；下载目录与文件名在下载页，存储页不能再提
    @Test
    fun onlyTheDownloadsPageAdvertisesWhereDownloadsAreSaved() {
        val savingTerms = mapOf(
            Locale.SIMPLIFIED_CHINESE to listOf("保存位置", "文件名"),
            Locale.ENGLISH to listOf("folder", "file name")
        )
        savingTerms.forEach { (locale, terms) ->
            val downloads = localizedString(locale, SettingsPage.Downloads.descriptionRes)
            val storage = localizedString(locale, SettingsPage.Storage.descriptionRes)
            terms.forEach { term ->
                assertTrue("$locale \"$downloads\" leaves out \"$term\"", downloads.contains(term, ignoreCase = true))
                assertFalse("$locale \"$storage\" mentions \"$term\"", storage.contains(term, ignoreCase = true))
            }
        }
    }

    private fun localizedString(locale: Locale, resId: Int): String {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration).getString(resId)
    }
}
