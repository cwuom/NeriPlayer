package moe.ouom.neriplayer.ui.onboarding

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.startup.permission.StartupMediaPermission
import moe.ouom.neriplayer.core.startup.permission.StartupNotificationPermission

private const val STARTUP_PERMISSION_SETTLE_MILLIS = 500L
private const val STARTUP_PERMISSION_WARNING_GAP_MILLIS = 180L

/** 通知和本地音乐权限；没给通知权限就要离开时，先说明一次用途 */
@Stable
internal class StartupPermissions private constructor(
    private val scope: CoroutineScope,
    private val attempts: MutableIntState,
    private val warning: MutableState<Boolean>,
    notificationGranted: Boolean,
    mediaGranted: Boolean
) {
    val notificationSupported: Boolean = StartupNotificationPermission.isSupported(Build.VERSION.SDK_INT)
    var notificationGranted by mutableStateOf(notificationGranted)
        private set
    var mediaGranted by mutableStateOf(mediaGranted)
        private set
    var warningVisible: Boolean by warning
        private set
    val warningAttempt: Int get() = attempts.intValue

    /** 系统的授权框还开着，或者刚关上：这时的点按多半是点向授权框的 */
    private var requesting by mutableStateOf(false)
    private var settling by mutableStateOf(false)
    val allowNavigation: Boolean get() = shouldAdvanceStartupOnboarding(requesting, settling)

    val needsNotification: Boolean get() = notificationSupported && !notificationGranted

    private var launchNotification: () -> Unit = {}
    private var launchMedia: () -> Unit = {}

    fun requestNotification() {
        if (!notificationSupported) {
            notificationGranted = true
            return
        }
        begin()
        warningVisible = false
        launchNotification()
    }

    fun requestMedia() {
        begin()
        launchMedia()
    }

    /** 返回 true 表示弹出了说明，这一次先不离开 */
    fun warnBeforeLeaving(): Boolean {
        if (!shouldShowStartupNotificationPermissionWarning(notificationSupported, notificationGranted, attempts.intValue)) {
            return false
        }
        attempts.intValue += 1
        warningVisible = true
        return true
    }

    fun dismissWarning() {
        warningVisible = false
        if (hasFinishedStartupNotificationPermissionWarning(attempts.intValue)) return
        scope.launch {
            delay(STARTUP_PERMISSION_WARNING_GAP_MILLIS.milliseconds)
            warnBeforeLeaving()
        }
    }

    private fun begin() {
        requesting = true
        settling = true
    }

    private fun end() {
        requesting = false
        scope.launch {
            delay(STARTUP_PERMISSION_SETTLE_MILLIS.milliseconds)
            settling = false
        }
    }

    private fun onNotificationResult(granted: Boolean) {
        NPLogger.i("StartupOnboarding", "Notification permission result: granted=$granted")
        notificationGranted = granted
        if (granted) {
            warningVisible = false
            attempts.intValue = 0
        } else {
            warnBeforeLeaving()
        }
        end()
    }

    private fun onMediaResult(granted: Boolean) {
        mediaGranted = granted
        end()
    }

    companion object {
        @Composable
        fun remember(): StartupPermissions {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            val attempts = rememberSaveable { mutableIntStateOf(0) }
            val warning = rememberSaveable { mutableStateOf(false) }
            val notification = StartupNotificationPermission.permission
            val media = StartupMediaPermission.permissionFor(Build.VERSION.SDK_INT)
            val state = remember(context) {
                StartupPermissions(scope, attempts, warning, context.isGranted(notification), context.isGranted(media))
            }
            val askNotification = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission(), state::onNotificationResult
            )
            val askMedia = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), state::onMediaResult)
            state.launchNotification = { askNotification.launch(notification) }
            state.launchMedia = { askMedia.launch(media) }
            return state
        }
    }
}

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
