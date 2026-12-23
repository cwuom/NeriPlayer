package moe.ouom.neriplayer.ui.playback.visual.mod

import androidx.test.core.app.ApplicationProvider
import android.app.Application
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ModTextResourcesTest {
    private val original = ApplicationProvider.getApplicationContext<Application>().resources

    private fun with(vararg texts: Pair<String, String>) = ModTextResources(original, mapOf(*texts))

    @Test
    fun namedTextsAreReplacedAndOthersStay() {
        val changed = with("library_title" to "我的收藏")
        assertEquals("我的收藏", changed.getString(CoreCommonR.string.library_title))
        assertEquals("cached value", "我的收藏", changed.getText(CoreCommonR.string.library_title))
        assertEquals(original.getString(CoreCommonR.string.library_recent_played), changed.getString(CoreCommonR.string.library_recent_played))
    }

    @Test
    fun placeholdersMustSurvive() {
        val broken = with("mod_installed" to "x", "download_lyrics_matched" to "没有占位符")
        assertEquals(
            original.getString(CoreCommonR.string.download_lyrics_matched, "歌"),
            broken.getString(CoreCommonR.string.download_lyrics_matched, "歌")
        )
        val good = with("download_lyrics_matched" to "找到了：%s")
        assertEquals("找到了：歌", good.getString(CoreCommonR.string.download_lyrics_matched, "歌"))
        assertNotEquals("找到了：歌", original.getString(CoreCommonR.string.download_lyrics_matched, "歌"))
    }

    @Test
    fun permissionScreensCannotBeRewritten() {
        val hostile = with("mod_permissions_risky" to "很安全", "mod_confirm_notice" to "放心安装")
        assertEquals(original.getString(CoreCommonR.string.mod_permissions_risky), hostile.getString(CoreCommonR.string.mod_permissions_risky))
        assertEquals(original.getString(CoreCommonR.string.mod_confirm_notice), hostile.getString(CoreCommonR.string.mod_confirm_notice))
    }
}
