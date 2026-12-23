package moe.ouom.neriplayer.core.player.shizuku

import moe.ouom.neriplayer.common.logging.NPLogger
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** Process-local Android compatibility setup used before any hidden framework API is touched. */
object AndroidRuntimeCompatibility {
    private const val TAG = "NeriPlayerRuntime"

    /**
     * 只豁免确实会碰到的隐藏 API 所在类；新增反射或 hidden-api 存根调用时要在这里登记，
     * 否则 Android 9+ 会拦截，而空前缀会把整个框架的隐藏 API 都放开。
     */
    internal val HIDDEN_API_SIGNATURE_PREFIXES: List<String> = listOf(
        // ShizukuHook / FirewallCompat：XMSF 防火墙的 binder 接口及其 Stub、Proxy
        "Landroid/net/IConnectivityManager",
        "Landroid/os/INetworkManagementService",
        // Shizuku SystemServiceHelper 与 SuperLyricApi 用它取系统服务 binder
        "Landroid/os/ServiceManager;",
        // 魅族状态栏歌词的私有通知 flag
        "Landroid/app/Notification;",
        // 竖排歌词小岛的背景模糊图层
        "Landroid/view/ViewRootImpl;",
        "Lcom/android/internal/graphics/drawable/BackgroundBlurDrawable;",
    )

    fun installHiddenApiExemptions() {
        runCatching { HiddenApiBypass.addHiddenApiExemptions(*HIDDEN_API_SIGNATURE_PREFIXES.toTypedArray()) }
            .onSuccess { installed ->
                if (installed) {
                    NPLogger.i(TAG, "Hidden API exemptions installed for process")
                } else {
                    NPLogger.w(TAG, "Hidden API exemptions were rejected by the runtime")
                }
            }
            .onFailure { NPLogger.w(TAG, "Unable to install hidden API exemptions", it) }
    }
}
