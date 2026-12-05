package moe.ouom.neriplayer.platform.youtube.api.potoken

import android.app.Application
import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class YouTubeWebPoTokenWarmSessionTest {

    @Before
    fun useTestMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a foreground login that starts while the page is being prepared is not reported as an unusable page`() =
        runTest {
            // warmSession 自己的两次检查都还没在登录，准备页面时才开始；报 false 会白白开启 tokenless 优先
            val provider = YouTubeWebPoTokenProvider(
                context = RuntimeEnvironment.getApplication(),
                authProvider = { YouTubeAuthBundle() },
                webSession = LoginStartsAfterChecks(checksBeforeLogin = 2)
            )

            assertNull(provider.warmSession())
        }

    private class LoginStartsAfterChecks(private val checksBeforeLogin: Int) : YouTubeWebSession {
        private var checks = 0

        override val isForegroundLoginActive: Boolean
            get() = ++checks > checksBeforeLogin

        override val foregroundLoginSkipReason: String = "foreground login"

        override fun applyAuthCookies(cookieManager: CookieManager, cookies: Map<String, String>) = Unit
    }
}
