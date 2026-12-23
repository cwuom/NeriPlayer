package moe.ouom.neriplayer.common.locale

import android.content.Context
import android.telephony.TelephonyManager
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onStart

/** 按 [RegionSignals] 判断的结果，系统语言、时区或 SIM 卡变化后由 [refresh] 更新 */
object DeviceRegion {
    private val state = MutableStateFlow<Boolean?>(null)
    val mainlandChina = state.asStateFlow()

    fun read(context: Context): RegionSignals {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        return RegionSignals(
            simCountry = countryOrEmpty { telephony?.simCountryIso },
            networkCountry = countryOrEmpty { telephony?.networkCountryIso },
            systemLocale = DeviceLocale.read(context),
            timeZoneId = TimeZone.getDefault().id
        )
    }

    /** 平板、车机这类没有蜂窝网络的设备，读取时可能直接抛异常，当作没有这项信息 */
    private inline fun countryOrEmpty(read: () -> String?): String = try {
        read().orEmpty()
    } catch (_: UnsupportedOperationException) {
        ""
    }

    fun refresh(context: Context) {
        state.value = read(context).isMainlandChina
    }

    fun observe(context: Context) = mainlandChina.onStart { refresh(context) }
}
