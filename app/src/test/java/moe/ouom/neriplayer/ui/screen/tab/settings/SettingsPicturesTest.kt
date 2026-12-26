package moe.ouom.neriplayer.ui.screen.tab.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 每个设置页留两张图：默认风格的浅色中文，和简洁风格的深色英文 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h6000dp-hdpi")
class SettingsPicturesTest {
    @get:Rule(order = 0)
    val app = SettingsAppRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var page by mutableStateOf<SettingsPage?>(null)
    private var style by mutableStateOf(UiStyle.Material)

    @Test
    fun `settings pages are drawn for comparison`() {
        composeRule.setContent {
            val clean = style == UiStyle.Clean
            val language = if (clean) LanguageManager.Language.ENGLISH else LanguageManager.Language.CHINESE
            composeRule.activity.TestSettingsPage(page, language, style, dark = clean)
        }
        for (shownStyle in listOf(UiStyle.Material, UiStyle.Clean)) {
            for (shown in listOf(null) + settingsPagesToTest.minus(NEVER_THE_SAME)) {
                composeRule.runOnIdle { style = shownStyle; page = shown }
                settle()
                composeRule.runOnIdle {
                    PagePictures.save("settings-${shown?.name ?: "Start"}-${shownStyle.name}", composeRule.activity.window.decorView)
                }
            }
        }
    }

    /** 有的内容在后台读完设置才出现，waitForIdle 不会等它 */
    private fun settle() = repeat(3) {
        composeRule.waitForIdle()
        Thread.sleep(40)
    }

    private companion object {
        /** 关于页和更新页显示版本号，存储页显示当时扫描到的大小 */
        val NEVER_THE_SAME = setOf(
            SettingsPage.About, SettingsPage.AppUpdate, SettingsPage.Storage, SettingsPage.StorageCacheDetails
        )
    }
}
