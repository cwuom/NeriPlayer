package moe.ouom.neriplayer.core.player.hold

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.library.isStorageVolumeNamed

private const val TAG = "NERI-StorageHold"

/**
 * 存储卡和 U 盘的弹出、挂载通知。只在插拔时才有，播放器存在期间一直监听没有额外开销。
 *
 * 卸载开始后系统只等零点几秒，就会结束还占着卡上文件的应用。应用在后台时广播要排队，常常来不及，
 * 所以 Android 11 起同时用直接送达的存储卷回调；卷已经从系统里消失时回调不会来，这时仍靠广播
 */
internal class PlaybackStorageMonitor(
    context: Context,
    private val onEvent: (StorageVolumeEvent) -> Unit
) {
    private val context = context.applicationContext
    private val storage: StorageManager? = this.context.getSystemService(StorageManager::class.java)
    private var registered = false
    private var stopVolumeCallback: (() -> Unit)? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val event = storageVolumeEvent(intent.action, intent.data?.path) ?: return
            if (event is StorageVolumeEvent.Ejecting && isMountedAgain(event.path)) {
                NPLogger.i(TAG, "ignored a late eject broadcast, the volume is mounted again: ${event.path}")
                return
            }
            report(event)
        }
    }

    fun start() {
        if (registered) return
        runCatching {
            ContextCompat.registerReceiver(context, receiver, storageVolumeIntentFilter(), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }.onFailure { error -> NPLogger.w(TAG, "storage receiver registration failed", error) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) startVolumeCallback()
    }

    fun stop() {
        stopVolumeCallback?.invoke()
        stopVolumeCallback = null
        if (!registered) return
        registered = false
        runCatching { context.unregisterReceiver(receiver) }
            .onFailure { error -> NPLogger.w(TAG, "storage receiver was not registered", error) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun startVolumeCallback() {
        val manager = storage?.takeIf { stopVolumeCallback == null } ?: return
        val callback = object : StorageManager.StorageVolumeCallback() {
            override fun onStateChanged(volume: StorageVolume) {
                storageVolumeStateEvent(volume.state, volume.uuid)?.let(::report)
            }
        }
        runCatching { manager.registerStorageVolumeCallback(ContextCompat.getMainExecutor(context), callback) }
            .onSuccess { stopVolumeCallback = { runCatching { manager.unregisterStorageVolumeCallback(callback) } } }
            .onFailure { error -> NPLogger.w(TAG, "storage volume callback registration failed", error) }
    }

    private fun report(event: StorageVolumeEvent) {
        NPLogger.i(TAG, "storage volume changed: $event")
        onEvent(event)
    }

    /** 后台的广播可能在卡插回以后才送到。系统不认识的卷查不到状态，照常当作弹出 */
    private fun isMountedAgain(path: String): Boolean = storage?.storageVolumes.orEmpty().any { volume ->
        isStorageVolumeNamed(path, volume.uuid) && storageVolumeStateEvent(volume.state, volume.uuid) is StorageVolumeEvent.Mounted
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

/** 弹出以后系统不再给出卷的目录，存储卡和 U 盘都挂在 /storage/编号 下。内部存储没有编号，返回 null */
internal fun storageVolumeStateEvent(state: String?, uuid: String?): StorageVolumeEvent? {
    if (uuid.isNullOrBlank()) return null
    val path = "/storage/$uuid"
    return when (state) {
        Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY -> StorageVolumeEvent.Mounted(path)
        in EJECTING_STATES -> StorageVolumeEvent.Ejecting(path)
        else -> null
    }
}

private val EJECTING_STATES = listOf(
    Environment.MEDIA_EJECTING,
    Environment.MEDIA_UNMOUNTED,
    Environment.MEDIA_BAD_REMOVAL,
    Environment.MEDIA_REMOVED
)

/** 直接拔掉时可能收不到弹出通知，只有后面几个 */
private val EJECTING_ACTIONS = listOf(
    Intent.ACTION_MEDIA_EJECT,
    Intent.ACTION_MEDIA_UNMOUNTED,
    Intent.ACTION_MEDIA_BAD_REMOVAL,
    Intent.ACTION_MEDIA_REMOVED
)
