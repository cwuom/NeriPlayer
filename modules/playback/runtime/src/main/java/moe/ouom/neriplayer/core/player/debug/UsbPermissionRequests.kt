package moe.ouom.neriplayer.core.player.debug

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import moe.ouom.neriplayer.core.player.usb.device.hasAmbiguousUnnamedUsbHost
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
        val GRANT_CHECK_DELAYS_MS = longArrayOf(100L, 300L, 600L, 2_000L)
    }

    private data class Target(val device: UsbDevice, val identity: String, val granted: Boolean)
    private data class Request(val id: Long, val identity: String)
    private data class Answer(val identity: String, val allowed: Boolean, val atMs: Long)

    @Volatile
    var lastEvent: UsbPermissionDebugEvent? = null
        private set

    private var nextId = SystemClock.elapsedRealtimeNanos()
    private var answer: Answer? = null
    private var pending: Request? = null
    private var registered: Context? = null
    private val grantChecks by lazy { Handler(Looper.getMainLooper()) }

    private fun candidates(context: Context, manager: UsbManager): List<Target>? = readUsbDeviceInfo {
        val key = selectedKey(context)
        val hosts = manager.deviceList.values.filter { it.hasAudioStreamingInterface() }
        // 暂时无法区分同型号设备时保留尚未答复的授权请求
        if (hosts.hasAmbiguousUnnamedUsbHost(key, { it.vendorId }, { it.productId })) return@readUsbDeviceInfo null
        hosts.filter { it.matchesUsbExclusiveDeviceKey(key) }
            .map { Target(it, it.identity(), manager.hasPermission(it)) }
    }

    fun ensure(context: Context, reason: String): Boolean {
        val app = context.applicationContext ?: context
        val notify = synchronized(this) {
            val manager = app.usbServiceOrNull() ?: return false
            val devices = candidates(app, manager) ?: return false
            retireMissing(devices)
            val target = selectUsbPermissionTarget(devices) { it.granted } ?: return false
            if (!target.granted) {
                requestIfNeeded(app, manager, target)
                return false
            }
            // 权限可能先于广播可见，不能提前注销同一请求的接收器
            if (pending?.identity != target.identity) release()
            finishGrant(target, "$reason:already_granted")
        }
        if (notify) onGranted()
        return true
    }

    private fun retireMissing(devices: List<Target>) {
        // 只有完整扫描才能确认目标已离开，服务暂不可用时仍保留原弹窗的回调
        pending?.let { request ->
            if (devices.none { it.identity == request.identity }) release()
        }
        answer?.let { result ->
            if (devices.none { it.identity == result.identity }) answer = null
        }
    }

    private fun requestIfNeeded(app: Context, manager: UsbManager, target: Target) {
        // 重连轮询不能替换还在等待用户确认的系统弹窗
        if (pending?.identity == target.identity) return
        val previous = answer
        if (previous?.identity == target.identity && SystemClock.elapsedRealtime() - previous.atMs < COOLDOWN_MS) return
        answer = null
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
        val allowed = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
        val result = Answer(request.identity, allowed, SystemClock.elapsedRealtime())
        answer = result
        if (!allowed) {
            lastEvent = readUsbDeviceInfo { device.event(false, "permission_result") }
            return false
        }
        return verifyGrant(context, result, 0)
    }

    // 这是一次性广播，系统权限和设备列表可能稍晚才可见，只在短时间内核实同一份答复
    @Synchronized
    private fun verifyGrant(context: Context, result: Answer, attempt: Int): Boolean {
        if (answer !== result) return false
        val devices = context.usbServiceOrNull()?.let { candidates(context, it) }
        if (devices != null) {
            val target = selectUsbPermissionTarget(devices) { it.granted }
            if (target?.identity != result.identity) {
                answer = null
                return false
            }
            if (target.granted) return finishGrant(target, "permission_result")
            lastEvent = readUsbDeviceInfo { target.device.event(false, "permission_unconfirmed") }
        }
        val delay = GRANT_CHECK_DELAYS_MS.getOrNull(attempt)
        if (delay == null) {
            answer = null
        } else {
            grantChecks.postDelayed({
                if (verifyGrant(context, result, attempt + 1)) onGranted()
            }, delay)
        }
        return false
    }

    private fun finishGrant(target: Target, reason: String): Boolean {
        val result = answer
        answer = null
        lastEvent = readUsbDeviceInfo { target.device.event(true, reason) }
        return result?.identity == target.identity && result.allowed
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
