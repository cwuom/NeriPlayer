package moe.ouom.neriplayer.core.player.shizuku

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidRuntimeCompatibilityTest {
    private val prefixes = AndroidRuntimeCompatibility.HIDDEN_API_SIGNATURE_PREFIXES

    private fun isExempted(jvmClassName: String): Boolean {
        val descriptor = "L" + jvmClassName.replace('.', '/') + ";->member"
        return prefixes.any(descriptor::startsWith)
    }

    @Test
    fun `no prefix opens a whole package or the entire framework`() {
        prefixes.forEach { prefix ->
            assertTrue(
                "prefix must name a framework class: $prefix",
                prefix.startsWith("Landroid/") || prefix.startsWith("Lcom/android/internal/")
            )
            assertFalse("package-wide prefix: $prefix", prefix.endsWith("/"))
            assertTrue("prefix must name a class: $prefix", prefix.substringAfterLast('/').first().isUpperCase())
        }
    }

    @Test
    fun `every hidden framework class the app reaches stays exempted`() {
        listOf(
            // ShizukuHook typed path and FirewallCompat reflective fallback
            "android.net.IConnectivityManager",
            "android.net.IConnectivityManager\$Stub",
            "android.net.IConnectivityManager\$Stub\$Proxy",
            "android.os.INetworkManagementService",
            "android.os.INetworkManagementService\$Stub",
            "android.os.INetworkManagementService\$Stub\$Proxy",
            // rikka.shizuku.SystemServiceHelper and com.hchen.superlyricapi.internal.BinderHub
            "android.os.ServiceManager",
            // FlymeStatusBarLyricSupport private ticker flags
            "android.app.Notification",
            // SideIslandBlur
            "android.view.ViewRootImpl",
            "com.android.internal.graphics.drawable.BackgroundBlurDrawable",
        ).forEach { className ->
            assertTrue("$className lost its exemption", isExempted(className))
        }
    }

    @Test
    fun `unrelated hidden framework classes are no longer exempted`() {
        listOf(
            "android.app.ActivityThread",
            "android.os.SystemProperties",
            "android.app.IActivityManager",
            "android.content.IContentProvider",
            "dalvik.system.VMRuntime",
        ).forEach { className ->
            assertFalse("$className must not be exempted", isExempted(className))
        }
    }
}
