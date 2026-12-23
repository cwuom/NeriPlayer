package moe.ouom.neriplayer.ui.i18n

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLHandshakeException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicNotice
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicNoticeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [32], application = Application::class)
class FailureReasonTest {
    @Test
    fun `system network errors become a sentence in the current language`() {
        val error = UnknownHostException("Unable to resolve host \"music.example\": No address associated with hostname")

        assertEquals("找不到服务器，请检查网络或代理设置", resources("zh").describeFailure(error))
        assertEquals("Can't find the server. Check your network or proxy.", resources("en").describeFailure(error))
    }

    @Test
    fun `specific causes win over the general socket error`() {
        assertReason(AppR.string.failure_timeout, SocketTimeoutException("timeout"))
        assertReason(AppR.string.failure_connect, ConnectException("ECONNREFUSED"))
        assertReason(AppR.string.failure_connection_lost, SocketException("Connection reset"))
        assertReason(AppR.string.failure_connection_lost, EOFException())
        assertReason(AppR.string.failure_secure_connection, SSLHandshakeException("chain"))
        assertReason(AppR.string.failure_file_missing, FileNotFoundException("/storage/x"))
        assertReason(AppR.string.failure_permission, SecurityException("denied"))
    }

    @Test
    fun `the real cause is found inside wrappers`() {
        assertReason(AppR.string.failure_unknown_host, IOException("request failed", RuntimeException(UnknownHostException())))
    }

    @Test
    fun `platform codes keep their own advice`() {
        assertReason(CoreCommonR.string.error_netease_risk_control, NeteaseRiskControlException(-462, null), -462)
        assertReason(CoreCommonR.string.error_netease_throttled, NeteaseThrottledException(405, null), 405)
        assertReason(CoreCommonR.string.error_netease_api_code, NeteaseApiException(500, "x"), 500)
    }

    @Test
    fun `every music server failure has its own text`() {
        val texts = SubsonicFailureKind.entries.map { resources("en").describeFailure(SubsonicException(0, "x", it)) }

        assertEquals(texts.size, texts.toSet().size)
        assertFalse(texts.any(String::isBlank))
    }

    @Test
    fun `the reason given by YouTube is shown as it is`() {
        val notice = "YouTube Music isn't available in your area."

        assertEquals(UiText.Literal(notice), failureReason(YouTubeMusicNoticeException(YouTubeMusicNotice(notice))))
    }

    @Test
    fun `unrecognized errors show their message and blank ones a plain sentence`() {
        assertEquals(UiText.Literal("disk layout changed"), failureReason(IllegalStateException("disk layout changed")))
        assertReason(AppR.string.failure_unknown, IllegalStateException(" "))
        assertReason(AppR.string.failure_unknown, IOException())
        assertTrue(resources("en").describeFailure(IOException()).isNotBlank())
    }

    @Test
    fun `internal Chinese messages only appear in the Chinese interface`() {
        val original = Locale.getDefault()
        val error = IllegalStateException("歌单已被删除")
        try {
            Locale.setDefault(Locale.forLanguageTag("zh"))
            assertEquals(UiText.Literal("歌单已被删除"), failureReason(error))
            Locale.setDefault(Locale.GERMAN)
            assertReason(AppR.string.failure_unknown, error)
        } finally {
            Locale.setDefault(original)
        }
    }

    private fun assertReason(expected: Int, error: Throwable, vararg arguments: Any?) =
        assertEquals(UiText.Resource(expected, arguments.toList()), failureReason(error))

    private fun resources(language: String): Resources {
        val base = ApplicationProvider.getApplicationContext<Application>()
        val configuration = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        return base.createConfigurationContext(configuration).resources
    }
}
