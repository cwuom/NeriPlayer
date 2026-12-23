package moe.ouom.neriplayer.core.player.service.lyrics

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback

/**
 * Owns the HyperOS Focus notification as a separate special-use foreground service.
 *
 * HyperOS rejects the Focus payload when it is posted as an ordinary notification from the
 * playback process. Keeping this notification in a dedicated lyric FGS mirrors the lifecycle
 * expected by the Super Island renderer without changing the app's media-session notification.
 */
internal class XiaomiSuperIslandLyricService : Service() {
    companion object {
        const val TAG = "NeriPlayerSuperIslandSvc"
        const val ACTION_PUBLISH = "moe.ouom.neriplayer.action.PUBLISH_SUPER_ISLAND_LYRIC"
        const val ACTION_STOP = "moe.ouom.neriplayer.action.STOP_SUPER_ISLAND_LYRIC"
        const val NOTIFICATION_ID = 0x454c4c53

        @Volatile
        private var pendingNotification: Notification? = null

        @Volatile
        private var serviceRunning = false

        fun publish(context: Context, notification: Notification) {
            // Notification can contain a full-size album bitmap. Passing it through an Intent
            // exceeds Binder's 1 MB transaction limit on real tracks, so the same-process
            // service receives it from this in-memory hand-off instead.
            pendingNotification = notification
            val intent = Intent(context, XiaomiSuperIslandLyricService::class.java)
                .setAction(ACTION_PUBLISH)
            val result = runCatching {
                if (serviceRunning) {
                    // Once the special-use FGS exists, startForegroundService on every lyric
                    // update needlessly re-enters the system's FGS start path.
                    context.startService(intent)
                } else {
                    ContextCompat.startForegroundService(context, intent)
                }
            }.recoverCatching { error ->
                NPLogger.fallback(TAG, "Super Island lyric service rejected the update, restart it in foreground", error)
                // A ROM may have stopped the service between two lyric ticks. Re-enter through
                // the foreground path instead of dropping the island update.
                serviceRunning = false
                ContextCompat.startForegroundService(context, intent)
            }
            if (result.isFailure) {
                result.exceptionOrNull()?.let { error ->
                    NPLogger.w(TAG, "Unable to start Super Island lyric foreground service", error)
                }
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .notify(NOTIFICATION_ID, notification)
            }
        }

        fun stop(context: Context) {
            // A publish still in flight will find no notification and shut itself down after
            // satisfying its startForeground() contract.
            pendingNotification = null
            if (!serviceRunning) return
            serviceRunning = false
            val intent = Intent(context, XiaomiSuperIslandLyricService::class.java)
                .setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
                .onFailure { error -> NPLogger.w(TAG, "Unable to stop Super Island lyric service", error) }
        }
    }

    private val notificationManager by lazy {
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        serviceRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PUBLISH -> {
                val notification = pendingNotification
                if (notification != null) {
                    publish(notification)
                } else {
                    // Started through startForegroundService() but cleared before delivery. The
                    // FGS contract still requires startForeground(), otherwise the system kills
                    // the process with ForegroundServiceDidNotStartInTimeException.
                    NPLogger.d(TAG, "Super Island lyric was cleared before the service started")
                    ensureForeground(buildWarmNotification())
                    stopLyricForeground(startId)
                }
            }
            ACTION_STOP -> if (pendingNotification == null) {
                stopLyricForeground(startId)
            } else {
                // 停止指令送达前又来了新歌词，后面还排着一次前台启动，这时停掉服务会被系统判为违约并杀进程
                NPLogger.d(TAG, "Super Island lyric resumed before the stop request arrived")
                serviceRunning = true
            }
            else -> {
                if (!foregroundStarted) {
                    ensureForeground(buildWarmNotification())
                    stopLyricForeground(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureForeground(notification: Notification) {
        if (foregroundStarted) return
        runCatching {
            startForegroundWithType(notification)
            foregroundStarted = true
        }.onFailure { error ->
            NPLogger.w(TAG, "Unable to enter Super Island lyric foreground service", error)
        }
    }

    private fun publish(notification: Notification) {
        if (!foregroundStarted) {
            val startedWithLyric = runCatching {
                // The Focus payload is already a valid foreground notification. Posting it
                // directly avoids the old warm-notification -> Focus-notification pair, which
                // made SystemUI inflate the same island twice on its first appearance.
                startForegroundWithType(notification)
                foregroundStarted = true
                NPLogger.d(TAG, "Super Island lyric foreground service started with Focus payload")
            }.logFallback(TAG) { "Focus payload rejected by startForeground, try warm payload" }.isSuccess
            if (!startedWithLyric) {
                // Preserve the previous best-effort rendering path if this particular ROM rejects
                // a Focus payload during startForeground. The fallback still keeps the island alive,
                // but it is only used on ROMs that require the warm notification handshake.
                ensureForeground(buildWarmNotification())
                if (!foregroundStarted) {
                    stopSelf()
                    return
                }
                NPLogger.d(TAG, "Super Island lyric foreground service started with warm payload")
            }
        }
        // 前一次停止可能没停掉服务，状态不改回来，之后的停止请求会被当成服务没在运行
        serviceRunning = true
        // Keep an explicit notify() after startForeground(). Some HyperOS builds accept the
        // foreground notification but do not pass its Focus extras to SystemUI until the same
        // notification is updated through NotificationManager.
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildWarmNotification(): Notification =
        Notification.Builder(this, XiaomiSuperIslandLyricBridge.CHANNEL_ID)
            .setSmallIcon(moe.ouom.neriplayer.common.R.drawable.ic_lyrics_24)
            .setContentTitle("")
            .setContentText("")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
            }
            .build()

    private fun stopLyricForeground(startId: Int) {
        foregroundStarted = false
        serviceRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        // 之后还有启动请求时服务会留下来，由那次请求重新进入前台
        stopSelfResult(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceRunning = false
        foregroundStarted = false
        pendingNotification = null
        super.onDestroy()
    }
}
