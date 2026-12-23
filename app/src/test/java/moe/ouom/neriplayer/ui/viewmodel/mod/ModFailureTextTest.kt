package moe.ouom.neriplayer.ui.viewmodel.mod

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.runtime.ModTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModFailureTextTest {
    private val resources = ApplicationProvider.getApplicationContext<Application>().resources

    private fun page(error: IOException) = modFailureText(error, CoreCommonR.string.mod_load_failed).resolve(resources)
    private fun action(error: IOException) = modActionFailure(error, "同步", resources)

    @Test
    fun whatTheAppKnowsIsSaidInTheLanguageOfTheUser() {
        val missing = "需要「查看平台账号」权限，可以在设置 → 模组里打开"
        assertEquals(missing, page(ModDeniedException(ModPermission.PlatformRead, "permission platform.read is not granted")))
        assertEquals(missing, page(ModCallException("denied", "denied:platform.read")))
        assertEquals("还没有登录网易云音乐，请先在设置里登录", page(ModCallException("not signed in", "signed-out:netease")))
        assertEquals("模组没有在运行，确认它已经打开，然后再试一次", page(ModStoppedException()))
        assertEquals("模组一直没有回应，请稍后再试", page(ModTimeoutException("no answer within 20 s")))
        assertEquals("登录已过期，请重新登录", page(ModCallException(ModCallException.EXPIRED_MESSAGE, ModCallException.EXPIRED)))
        assertEquals("登录刚刚续好，请再试一次", page(ModCallException("renewed", ModCallException.RENEWED)))
    }

    @Test
    fun whatTheModSaysItselfIsKept() {
        assertEquals("没能完成：会员到期了", page(ModCallException("会员到期了", ModCallException.EXPIRED)))
        assertEquals("没能完成：boom", page(ModCallException("boom", "signed-out:nowhere")))
        assertEquals("没能完成：offline", page(IOException("offline")))
    }

    @Test
    fun anActionNamesTheModUnlessTheUserSaidNo() {
        assertEquals("同步: 模组没有在运行，确认它已经打开，然后再试一次", action(ModStoppedException()))
        assertEquals("同步: 会员到期了", action(ModCallException("会员到期了", ModCallException.EXPIRED)))
        assertEquals("模组「同步」没能完成这个操作", action(IOException("boom")))
        assertNull(action(ModCallException("the user did not agree", ModCallException.DECLINED)))
    }
}
