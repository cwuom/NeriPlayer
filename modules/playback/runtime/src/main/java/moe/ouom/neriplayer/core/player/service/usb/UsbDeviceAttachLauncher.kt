package moe.ouom.neriplayer.core.player.service.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 在后台处理 USB 设备接入，确认后回到作用域原来的线程继续。
 *
 * 打开 DAC 时会话锁要一直持有到所有候选格式试完，遇到不响应的设备可达数秒；此时再插入别的 USB 设备，
 * 主线程不能跟着等锁。
 *
 * @param admit 由会话控制器判断是否接受这个设备，可能等待会话锁
 * @param isStillAttached 等锁期间设备可能已经拔掉，拔掉就不再恢复播放
 */
internal fun CoroutineScope.launchUsbDeviceAttach(
    admit: () -> Boolean,
    isStillAttached: () -> Boolean,
    worker: CoroutineDispatcher = Dispatchers.IO,
    onAdmitted: () -> Unit
): Job = launch {
    if (withContext(worker) { admit() && isStillAttached() }) onAdmitted()
}

internal fun Context.isUsbDeviceAttached(device: UsbDevice?): Boolean {
    val name = device?.deviceName ?: return false
    return getSystemService(UsbManager::class.java)?.deviceList?.containsKey(name) == true
}
