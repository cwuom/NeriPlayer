package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh")
class NowPlayingFavoriteFailureTest {
    private val resources = ApplicationProvider.getApplicationContext<Application>().resources

    @Test
    fun `NetEase's own reason replaces the advice about sign-in and network`() {
        assertEquals(
            "网易云返回：当前环境异常，已取消喜欢",
            resources.neteaseFavoriteFailureText("当前环境异常，已取消喜欢")
        )
        assertEquals(
            "网易云收藏同步失败，请检查登录状态和网络后重试。",
            resources.neteaseFavoriteFailureText(null)
        )
    }
}
