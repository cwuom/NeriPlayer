package moe.ouom.neriplayer.core.recognition

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.appicon.AppIconStore

/** 识别系统声音时用户多半在别的应用里，进展和结果靠通知告诉他 */
internal object RecognitionNotifications {
    const val CAPTURE_ID = 4_710
    private const val RESULT_ID = 4_711
    private const val CHANNEL = "song_recognition"

    /** 识别其他应用的声音时一直挂着的通知，[title] 说正在做什么 */
    fun ongoing(context: Context, @StringRes title: Int, stop: Intent): Notification = builder(context)
        .setContentTitle(context.getString(title))
        .setOngoing(true)
        .addAction(
            0,
            context.getString(R.string.song_recognition_stop),
            PendingIntent.getService(context, 0, stop, PendingIntent.FLAG_IMMUTABLE)
        )
        .build()

    /** 声音已经够了，换掉“正在听”；停止按钮还在 */
    fun showMatching(context: Context, stop: Intent) =
        context.getSystemService(NotificationManager::class.java)
            .notify(CAPTURE_ID, ongoing(context, R.string.song_recognition_matching, stop))

    /** 没有通知权限时系统会直接丢掉，结果仍留在页面上 */
    fun showResult(context: Context, title: String, text: String?) {
        val notification = builder(context).setContentTitle(title).setContentText(text).setAutoCancel(true).build()
        context.getSystemService(NotificationManager::class.java).notify(RESULT_ID, notification)
    }

    fun clearResult(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(RESULT_ID)

    private fun builder(context: Context): NotificationCompat.Builder {
        // 正在放歌，通知不能出声
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(R.string.song_recognition_title),
            NotificationManager.IMPORTANCE_LOW
        )
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(AppIconStore.notificationIconRes(context))
            .setContentIntent(open?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) })
    }
}
