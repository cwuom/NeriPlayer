package moe.ouom.neriplayer.core.startup.app

import android.app.Application
import android.app.Instrumentation
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import moe.ouom.neriplayer.NeriPlayerApplication
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowApplication

@RunWith(AndroidJUnit4::class)
class LoginProcessStartupTest {
    @Test
    fun `login processes never install a player environment on application startup`() {
        val base = ApplicationProvider.getApplicationContext<Application>()
        val previousProcess = Application.getProcessName()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val previousLocale = Locale.getDefault()
        val previousPlayer = PlayerDependencies.replaceForTest(null)
        try {
            val processes = listOf(":netease_login", ":bili_web_login", ":youtube_web_login", ":mod_web_login")
            val installations = processes.count { suffix ->
                ShadowApplication.setProcessName(base.packageName + suffix)
                val app = Instrumentation.newApplication(NeriPlayerApplication::class.java, base.baseContext)
                app.onCreate()
                PlayerDependencies.replaceForTest(null) != null
            }
            assertEquals(0, installations)
        } finally {
            PlayerDependencies.replaceForTest(previousPlayer)
            ShadowApplication.setProcessName(previousProcess)
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
            Locale.setDefault(previousLocale)
        }
    }
}
