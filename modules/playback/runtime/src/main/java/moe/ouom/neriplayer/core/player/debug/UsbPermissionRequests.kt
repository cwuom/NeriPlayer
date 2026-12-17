package moe.ouom.neriplayer.core.player.debug

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import moe.ouom.neriplayer.core.player.usb.device.hasAudioStreamingInterface
import moe.ouom.neriplayer.core.player.usb.device.matchesUsbExclusiveDeviceKey
import moe.ouom.neriplayer.core.player.usb.device.readUsbDeviceInfo
import moe.ouom.neriplayer.core.player.usb.device.usbServiceOrNull
import moe.ouom.neriplayer.data.model.playback.usb.UsbPermissionDebugEvent

// 自动选择时沿用唯一已授权的 DAC，不能替用户从多台未授权设备里选一台
internal fun <T> selectUsbPermissionTarget(candidates: List<T>, granted: (T) -> Boolean): T? {
    val permitted = candidates.filter(granted)
    return permitted.ifEmpty { candidates }.singleOrNull()
}

internal class UsbPermissionRequests(
    private val selectedKey: (Context) -> String,
    private val onGranted: () -> Unit
) {
    private companion object {
        const val ACTION = "moe.ouom.neriplayer.action.USB_EXCLUSIVE_PERMISSION"
        const val REQUEST_ID = "neriplayer.usb.request"
        const val COOLDOWN_MS = 3_000L
    }

    private data class Target(val device: UsbDevice, val identity: String, val granted: Boolean)
    private data class Request(val id: Long, val identity: String)
    private data class Denial(val identity: String, val atMs: Long)

    @Volatile
    var lastEvent: UsbPermissionDebugEvent? = null
        private set

    private var nextId = SystemClock.elapsedRealtimeNanos()
    private var lastDenial: Denial? = null
    private var pending: Request? = null
    private var registered: Context? = null

    private fun candidates(context: Context, manager: UsbManager): List<Target>? = readUsbDeviceInfo {
        val key = selectedKey(context)
        manager.deviceList.values
            .filter { it.hasAudioStreamingInterface() && it.matchesUsbExclusiveDeviceKey(key) }
            .map { Target(it, it.identity(), manager.hasPermission(it)) }
    }

    @Synchronized
    fun ensure(context: Context, reason: String): Boolean {
        val app = context.applicationContext ?: context
        val manager = app.usbServiceOrNull() ?: return false
        val devices = candidates(app, manager) ?: return false
        // 只有完整扫描才能确认目标已离开，服务暂不可用时仍保留原弹窗的回调
        pending?.let { request ->
            if (devices.none { it.identity == request.identity }) release()
        }
        val target = selectUsbPermissionTarget(devices) { it.granted } ?: return false
        if (target.granted) {
            // 授权可能先于广播可见，同一请求仍由结果接收器通知播放端一次
            if (pending?.identity != target.identity) release()
            lastDenial = null
            lastEvent = readUsbDeviceInfo { target.device.event(true, "$reason:already_granted") }
            return true
        }

        // 重连轮询不能替换还在等待用户确认的系统弹窗，冷却只针对已收到的拒绝
        if (pending?.identity == target.identity) return false
        val denied = lastDenial
        if (denied?.identity == target.identity && SystemClock.elapsedRealtime() - denied.atMs < COOLDOWN_MS) {
            return false
        }
        val request = Request(++nextId, target.identity)
        pending = request
        val requested = readUsbDeviceInfo {
            register(app)
            val intent = Intent(ACTION).setPackage(app.packageName).putExtra(REQUEST_ID, request.id)
            val flags = PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT
            manager.requestPermission(target.device, PendingIntent.getBroadcast(app, 0, intent, flags))
            true
        }
        if (requested != true) release()
        return false
    }

    private fun register(context: Context) {
        if (registered != null) return
        val filter = IntentFilter(ACTION).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = context
    }

    private fun release() {
        pending = null
        val context = registered ?: return
        registered = null
        readUsbDeviceInfo { context.unregisterReceiver(receiver) }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> readUsbDeviceInfo { retireDetached(intent) }
                ACTION -> if (readUsbDeviceInfo { complete(context, intent) } == true) onGranted()
            }
        }
    }

    @Synchronized
    private fun retireDetached(intent: Intent) {
        val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
        if (pending?.identity == device.identity()) release()
    }

    @Synchronized
    private fun complete(context: Context, intent: Intent): Boolean {
        val request = pending ?: return false
        if (intent.getLongExtra(REQUEST_ID, -1L) != request.id) return false
        release()
        val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            ?: return false
        if (device.identity() != request.identity) return false
        // 请求弹窗期间用户可能切换 DAC 或拔出再接入，按当前设备和权限决定是否恢复
        val manager = context.usbServiceOrNull() ?: return false
        val devices = candidates(context, manager) ?: return false
        val target = selectUsbPermissionTarget(devices) { it.granted } ?: return false
        if (target.identity != request.identity) return false
        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && target.granted
        lastDenial = if (granted) null else Denial(target.identity, SystemClock.elapsedRealtime())
        lastEvent = device.event(granted, "permission_result")
        return granted
    }

    private fun UsbDevice.identity(): String = "$deviceId:$vendorId:$productId:$deviceName"

    private fun UsbDevice.event(granted: Boolean, reason: String) = UsbPermissionDebugEvent(
        deviceName = deviceName,
        vendorProductId = "0x${vendorId.toString(16).uppercase()}:0x${productId.toString(16).uppercase()}",
        granted = granted,
        atElapsedMs = SystemClock.elapsedRealtime(),
        reason = reason
    )
}
