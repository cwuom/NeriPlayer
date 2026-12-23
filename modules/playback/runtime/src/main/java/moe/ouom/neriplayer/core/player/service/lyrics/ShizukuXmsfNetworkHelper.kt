package moe.ouom.neriplayer.core.player.service.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.shizuku.ShizukuPermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.shizuku.ShizukuHook

/**
 * Capsulyric's retrying XMSF helper, adapted for NeriPlayer.
 *
 * The settings page owns the explicit permission request. Playback only waits
 * for a cold-start Shizuku binder and checks an already granted permission, so
 * a lyric update can never open a second permission dialog.
 */
internal object ShizukuXmsfNetworkHelper {
    private const val TAG = "NeriPlayerXmsf"
    private const val XMSF_PACKAGE = "com.xiaomi.xmsf"
    private const val MAX_RETRIES = 2
    private const val RETRY_DELAY_MS = 500L
    private const val PREFS_NAME = "xiaomi_super_island_xmsf"
    private const val KEY_BLOCKED = "xmsf_networking_blocked"

    /** True when a previous process may have died while XMSF networking was blocked. */
    fun isMarkedBlocked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BLOCKED, false)

    // commit() on purpose: the marker must be on disk before the firewall rule changes.
    @SuppressLint("UseKtx")
    private fun markBlocked(context: Context, blocked: Boolean): Boolean =
        prefs(context).edit().putBoolean(KEY_BLOCKED, blocked).commit()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    suspend fun setXmsfNetworkingEnabled(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        val uid = runCatching { appContext.packageManager.getPackageUid(XMSF_PACKAGE, 0) }
            .getOrElse { error ->
                NPLogger.i(TAG, "XMSF uid is unavailable: ${error.javaClass.simpleName}")
                // Any other failure says nothing about the rule, which may still be in place.
                if (error is PackageManager.NameNotFoundException) markBlocked(appContext, false)
                return false
            }
        // Playback must never open a permission dialog. The settings sheet is the explicit
        // permission entry point; here we only wait for a cold-start binder and check the grant.
        if (!ShizukuPermissionHelper.isPermissionGrantedWhenReady()) {
            NPLogger.w(TAG, "Shizuku is unavailable or permission is not granted")
            return false
        }

        return changeNetworking(appContext, uid, enabled)
    }

    internal suspend fun changeNetworking(
        appContext: Context,
        uid: Int,
        enabled: Boolean,
        isDenied: (Int) -> Boolean? = ShizukuHook::isPackageNetworkingDenied,
        applyRule: (Int, Boolean) -> Unit = ShizukuHook::setPackageNetworkingEnabled
    ): Boolean {
        return withContext(Dispatchers.IO) {
            // The marker means the rule is ours. A restriction set by another app is neither
            // taken over nor lifted, otherwise the next restore would silently undo it.
            if (!isMarkedBlocked(appContext) && (enabled || isDenied(uid) == true)) {
                NPLogger.d(TAG, "XMSF firewall rule left alone for uid=$uid, enabled=$enabled")
                return@withContext true
            }
            if (!enabled && !markBlocked(appContext, true)) {
                // Without the marker a killed process could never restore Xiaomi push.
                NPLogger.w(TAG, "XMSF stays online because the recovery marker could not be saved")
                return@withContext false
            }
            var lastFailure: Throwable? = null
            repeat(MAX_RETRIES) { attempt ->
                try {
                    applyRule(uid, enabled)
                    NPLogger.d(TAG, "XMSF networking ${if (enabled) "restored" else "blocked"} for uid=$uid")
                    if (enabled) markBlocked(appContext, false)
                    return@withContext true
                } catch (error: Throwable) {
                    lastFailure = error
                    NPLogger.w(TAG, "Capsulyric hook attempt ${attempt + 1}/$MAX_RETRIES failed", error)
                    if (attempt + 1 < MAX_RETRIES) delay(RETRY_DELAY_MS)
                }
            }
            NPLogger.w(TAG, "No compatible XMSF firewall backend", lastFailure)
            false
        }
    }
}
