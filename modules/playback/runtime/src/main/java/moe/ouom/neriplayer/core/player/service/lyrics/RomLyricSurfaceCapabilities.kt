package moe.ouom.neriplayer.core.player.service.lyrics

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.io.FileNotFoundException
import java.io.IOException
import moe.ouom.neriplayer.core.player.service.notification.FlymeStatusBarLyricSupport

/** 各厂商系统歌词出口在本机是否可用；设置入口的隐藏和运行期拦截都以这里为准 */
data class RomLyricSurfaceSupport(
    val flymeStatusBarLyrics: Boolean,
    val xiaomiSuperIsland: Boolean,
    val colorOsLockscreenLyrics: Boolean,
)

/** 入口可见性与 [moe.ouom.neriplayer.core.player.privileged.coloros.ColorOsPrivilegedBackendFactory] 的执行门槛共用 */
const val COLOROS_LOCKSCREEN_LYRICS_MIN_SDK = 36
const val COLOROS_SYSTEM_UI_PACKAGE = "com.android.systemui"
const val COLOROS_SYSTEM_UI_LYRIC_ASSET = "app_systemui_oplus_media_controller_config.xml"
private const val XIAOMI_FOCUS_PROTOCOL_SETTING = "notification_focus_protocol"

private val XIAOMI_FAMILY = setOf("xiaomi", "redmi", "poco")
private val COLOROS_FAMILY = setOf("oppo", "oneplus", "realme")

private fun matchesVendor(family: Set<String>, manufacturer: String?, brand: String?): Boolean =
    listOf(manufacturer, brand).any { value -> value?.trim()?.lowercase() in family }

/**
 * HyperOS 用焦点通知协议版本声明能力；读到版本就以它为准，读不到才退回厂商判断，
 * 避免把系统设置读取受限的真机误判为不支持。
 */
internal fun resolveXiaomiSuperIslandSupport(
    focusProtocol: String?,
    manufacturer: String?,
    brand: String?,
): Boolean {
    focusProtocol?.trim()?.toIntOrNull()?.let { return it > 0 }
    return matchesVendor(XIAOMI_FAMILY, manufacturer, brand)
}

/**
 * @param systemUiAssetPresent SystemUI 里是否有锁屏岛配置；null 表示无法探测，此时退回厂商判断
 */
internal fun resolveColorOsLockscreenLyricSupport(
    sdkInt: Int,
    systemUiAssetPresent: Boolean?,
    manufacturer: String?,
    brand: String?,
): Boolean {
    if (sdkInt < COLOROS_LOCKSCREEN_LYRICS_MIN_SDK) return false
    systemUiAssetPresent?.let { return it }
    return matchesVendor(COLOROS_FAMILY, manufacturer, brand)
}

/** 设备能力不会在运行期改变，首次探测后缓存 */
object RomLyricSurfaceCapabilities {
    @Volatile
    private var boundContext: Context? = null

    @Volatile
    private var cached: RomLyricSurfaceSupport? = null

    /** Application 启动时绑定，设置页这类拿不到 Context 的入口也能用同一份探测结果 */
    fun bind(context: Context) {
        boundContext = context.applicationContext
    }

    /** 未绑定 Context 时只能按厂商判断，系统能力一律视为无法探测 */
    val support: RomLyricSurfaceSupport
        get() = cached ?: synchronized(this) {
            cached ?: probe(boundContext).also { cached = it }
        }

    fun support(context: Context): RomLyricSurfaceSupport {
        if (boundContext == null) bind(context)
        return support
    }

    private fun probe(context: Context?): RomLyricSurfaceSupport = RomLyricSurfaceSupport(
        flymeStatusBarLyrics = FlymeStatusBarLyricSupport.isSupported,
        xiaomiSuperIsland = resolveXiaomiSuperIslandSupport(
            focusProtocol = context?.let(::readXiaomiFocusProtocol),
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
        ),
        colorOsLockscreenLyrics = resolveColorOsLockscreenLyricSupport(
            sdkInt = Build.VERSION.SDK_INT,
            systemUiAssetPresent = context?.takeIf {
                Build.VERSION.SDK_INT >= COLOROS_LOCKSCREEN_LYRICS_MIN_SDK
            }?.let(::probeColorOsSystemUiAsset),
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
        ),
    )

    private fun readXiaomiFocusProtocol(context: Context): String? = runCatching {
        Settings.System.getString(context.contentResolver, XIAOMI_FOCUS_PROTOCOL_SETTING)
    }.getOrNull()

    private fun probeColorOsSystemUiAsset(context: Context): Boolean? = try {
        context.createPackageContext(COLOROS_SYSTEM_UI_PACKAGE, 0).assets.open(COLOROS_SYSTEM_UI_LYRIC_ASSET).close()
        true
    } catch (_: FileNotFoundException) {
        false
    } catch (_: IOException) {
        null
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
