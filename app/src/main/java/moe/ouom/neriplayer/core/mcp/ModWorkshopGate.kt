package moe.ouom.neriplayer.core.mcp

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.mod.workshop.ModProposal
import moe.ouom.neriplayer.mod.workshop.ModWorkshop
import moe.ouom.neriplayer.mod.workshop.WorkshopTools

/**
 * 局域网服务里开发模组的那一半
 *
 * [allowed] 关着时一个工具也不给，随时关掉立刻生效，还在等用户答复的也一起作废
 */
internal class ModWorkshopGate(
    private val context: Context, scope: CoroutineScope, private val workshop: ModWorkshop, allowed: Flow<Boolean>
) {
    private val tools = WorkshopMcpExtension(WorkshopTools(workshop))
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Volatile
    private var open = false

    init {
        scope.launch {
            allowed.collect {
                open = it
                if (it) workshop.reopen() else workshop.close()
            }
        }
        scope.launch { workshop.proposals.collect(::announce) }
    }

    fun tools(): McpExtension? = tools.takeIf { open }

    fun close() {
        open = false
        workshop.close()
        notifications.cancel(NOTIFICATION_ID)
    }

    /** 应用开着时确认页会直接弹出来，在后台才需要通知 */
    private fun announce(waiting: List<ModProposal>) {
        val latest = waiting.lastOrNull() ?: return notifications.cancel(NOTIFICATION_ID)
        if (isOnScreen()) return
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.mcp_requests), NotificationManager.IMPORTANCE_HIGH)
        notifications.createNotificationChannel(channel)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_mcp_share)
            .setContentTitle(context.getString(R.string.mcp_request_title, latest.preview.manifest.name))
            .setContentText(context.getString(R.string.mcp_request_text))
            .setAutoCancel(true)
        if (launch != null) notification.setContentIntent(PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE))
        notifications.notify(NOTIFICATION_ID, notification.build())
    }

    private fun isOnScreen(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private companion object {
        const val CHANNEL = "mcp_mod_requests"
        const val NOTIFICATION_ID = 6581
    }
}
