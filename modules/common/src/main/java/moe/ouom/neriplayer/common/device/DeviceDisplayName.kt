package moe.ouom.neriplayer.common.device

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.util.Locale

/**
 * 给人看的本机名称。系统设置里的设备名称多为厂商市场名（如「一加 15」），
 * 拿不到时退回 厂商 + 型号。
 */
fun deviceDisplayName(context: Context): String {
    val settingsName = runCatching {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }.getOrNull()
    return deviceDisplayName(settingsName, Build.MANUFACTURER, Build.MODEL)
}

fun deviceDisplayName(settingsName: String?, manufacturer: String?, model: String?): String {
    settingsName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val maker = manufacturer.orEmpty().trim().replaceFirstChar { char ->
        if (char.isLowerCase()) char.titlecase(Locale.ROOT) else char.toString()
    }
    val code = model.orEmpty().trim()
    return when {
        code.startsWith(maker, ignoreCase = true) -> code
        maker.isEmpty() || code.isEmpty() -> maker + code
        else -> "$maker $code"
    }
}
