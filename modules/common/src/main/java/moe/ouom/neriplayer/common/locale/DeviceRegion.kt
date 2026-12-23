package moe.ouom.neriplayer.common.locale

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onStart

/**
 * 用来判断用户是否在中国大陆的本机信息，都不需要权限，也不联网
 *
 * [simCountry]、[networkCountry] 是两位国家代码，没有 SIM 卡或没有信号时为空
 */
data class RegionSignals(
    val simCountry: String,
    val networkCountry: String,
    val systemLocale: Locale,
    val timeZoneId: String
) {
    /**
     * 每一项各自加分或减分，合计为正才算大陆用户，其余都按海外处理
     *
     * SIM 卡和系统语言最能说明用户是谁；时区和当前网络只说明人在哪，出差旅行时会变，所以分数低
     */
    val isMainlandChina: Boolean
        get() = simScore + localeScore + timeZoneScore + networkScore > 0

    private val simScore: Int get() = countryScore(simCountry, SIM_WEIGHT)

    private val networkScore: Int get() = countryScore(networkCountry, NETWORK_WEIGHT)

    private val timeZoneScore: Int
        get() = when {
            // 刚开机还没联网校时的设备停在 UTC，看不出人在哪
            timeZoneId in UNSET_TIME_ZONES -> 0
            timeZoneId in MAINLAND_TIME_ZONES -> TIME_ZONE_WEIGHT
            else -> -TIME_ZONE_WEIGHT
        }

    private val localeScore: Int
        get() = when {
            systemLocale.usesTraditionalChinese -> -LOCALE_WEIGHT
            systemLocale.country == MAINLAND_COUNTRY -> LOCALE_WEIGHT
            systemLocale.language == "zh" && systemLocale.country.isEmpty() -> LOCALE_WEIGHT
            // 英文系统在国内也很常见，只能算很弱的依据
            systemLocale.language == "en" -> -ENGLISH_LOCALE_WEIGHT
            else -> -OTHER_LOCALE_WEIGHT
        }

    private fun countryScore(country: String, weight: Int): Int = when {
        country.isBlank() -> 0
        country.equals(MAINLAND_COUNTRY, ignoreCase = true) -> weight
        else -> -weight
    }

    private companion object {
        const val MAINLAND_COUNTRY = "CN"
        const val SIM_WEIGHT = 3
        const val LOCALE_WEIGHT = 3
        const val OTHER_LOCALE_WEIGHT = 2
        const val ENGLISH_LOCALE_WEIGHT = 1
        const val TIME_ZONE_WEIGHT = 2
        const val NETWORK_WEIGHT = 1
        val UNSET_TIME_ZONES = setOf("", "GMT", "UTC", "Etc/UTC", "Etc/GMT")
        val MAINLAND_TIME_ZONES = setOf(
            "Asia/Shanghai", "Asia/Urumqi", "Asia/Chongqing", "Asia/Chungking", "Asia/Harbin", "Asia/Kashgar", "PRC"
        )
    }
}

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
