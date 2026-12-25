package moe.ouom.neriplayer.core.player.hold

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import moe.ouom.neriplayer.common.logging.NPLogger

private const val TAG = "NERI-StorageHold"

/** 存储卡和 U 盘的弹出、挂载通知。这些广播只在插拔时才有，播放器存在期间一直监听没有额外开销 */
internal class PlaybackStorageMonitor(
    context: Context,
    private val onEvent: (StorageVolumeEvent) -> Unit
) {
    private val context = context.applicationContext
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val event = storageVolumeEvent(intent.action, intent.data?.path) ?: return
            NPLogger.i(TAG, "storage volume changed: $event")
            onEvent(event)
        }
    }

    fun start() {
        if (registered) return
        runCatching {
            ContextCompat.registerReceiver(context, receiver, storageVolumeIntentFilter(), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }.onFailure { error -> NPLogger.w(TAG, "storage receiver registration failed", error) }
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { context.unregisterReceiver(receiver) }
            .onFailure { error -> NPLogger.w(TAG, "storage receiver was not registered", error) }
    }
}

internal fun storageVolumeIntentFilter() = IntentFilter().apply {
    EJECTING_ACTIONS.forEach(::addAction)
    addAction(Intent.ACTION_MEDIA_MOUNTED)
    // 这几个广播都带着卷的路径，不写 scheme 就收不到
    addDataScheme("file")
}

internal fun storageVolumeEvent(action: String?, path: String?): StorageVolumeEvent? = when {
    path.isNullOrBlank() || path == "/" -> null
    action == Intent.ACTION_MEDIA_MOUNTED -> StorageVolumeEvent.Mounted(path)
    action in EJECTING_ACTIONS -> StorageVolumeEvent.Ejecting(path)
    else -> null
}

/** 直接拔掉时可能收不到弹出通知，只有后面几个 */
private val EJECTING_ACTIONS = listOf(
    Intent.ACTION_MEDIA_EJECT,
    Intent.ACTION_MEDIA_UNMOUNTED,
    Intent.ACTION_MEDIA_BAD_REMOVAL,
    Intent.ACTION_MEDIA_REMOVED
)
