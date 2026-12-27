package moe.ouom.neriplayer.util.platform

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.common.device.isLandscapeDevice

/** 从系统读到的设备特征，单独拿出来方便按各种电视盒子和车机的真实上报情况测试 */
internal data class DeviceTraits(
    val uiMode: Int,
    val touchscreen: Int,
    val touchscreenFeature: Boolean,
    val televisionFeature: Boolean,
    val automotiveFeature: Boolean,
    val computerFeature: Boolean,
    /** 屏幕本来就是横着装的 */
    val landscape: Boolean = false,
    /** 车机和电视盒子直接接电源，没有电池 */
    val battery: Boolean = true
)

/**
 * 是不是用遥控器操作的电视或盒子
 *
 * 不少盒子跑的是普通安卓，上报的界面类型和平板一样，只能从没有触摸屏认出来。
 * 没有触摸屏的电脑（ChromeOS、安卓桌面版）用键盘鼠标，仍然用普通界面
 */
internal fun isTelevision(traits: DeviceTraits): Boolean = when {
    traits.automotiveFeature || traits.computerFeature || isCarUiMode(traits.uiMode) -> false
    isTelevisionUiMode(traits.uiMode) || traits.televisionFeature -> true
    else -> !traits.touchscreenFeature && traits.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH
}

/**
 * 是不是装在车上的屏幕
 *
 * 手机连上 Android Auto 时也会上报车载模式，那时手里拿的还是手机，所以还要看屏幕是不是横着装的、有没有电池。
 * 后装车机大多只上报普通平板，从“横着装、能触摸、没有电池”认出来
 */
internal fun isCarScreen(traits: DeviceTraits): Boolean = when {
    traits.automotiveFeature -> true
    traits.computerFeature || isTelevision(traits) -> false
    isCarUiMode(traits.uiMode) -> traits.landscape || !traits.battery
    else -> traits.landscape && !traits.battery && traits.touchscreenFeature
}

internal fun isTelevisionUiMode(uiMode: Int): Boolean =
    uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

internal fun readDeviceTraits(context: Context): DeviceTraits {
    val packages = context.packageManager
    // 应用里会换上带语言和密度的配置，触摸屏和界面类型以系统给应用的那份为准
    val configuration = context.applicationContext.resources.configuration
    return DeviceTraits(
        uiMode = configuration.uiMode,
        touchscreen = configuration.touchscreen,
        touchscreenFeature = packages.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN),
        televisionFeature = TelevisionFeatures.any(packages::hasSystemFeature),
        automotiveFeature = packages.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE),
        computerFeature = ComputerFeatures.any(packages::hasSystemFeature),
        landscape = context.isLandscapeDevice(),
        battery = hasBattery(context)
    )
}

/** 读不到电池信息时当作有电池，仍然用普通界面 */
private fun hasBattery(context: Context): Boolean = runCatching {
    val state = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    state?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) ?: true
}.getOrDefault(true)

private val TelevisionFeatures = listOf(PackageManager.FEATURE_LEANBACK, "android.hardware.type.television")
private val ComputerFeatures = listOf("android.hardware.type.pc", "org.chromium.arc", "org.chromium.arc.device_management")

/** 画哪一套界面 */
internal enum class AppInterface {
    Touch, Tv, Car;

    val isTouch: Boolean get() = this == Touch
    val isCar: Boolean get() = this == Car

    /** 客厅里的大屏幕用浅色太刺眼，电视界面固定深色，不看用户选的和系统的 */
    fun followsSystemDark(chosen: Boolean): Boolean = chosen && this != Tv

    fun forcesDark(chosen: Boolean): Boolean = chosen || this == Tv
}

internal fun defaultInterface(traits: DeviceTraits): AppInterface = when {
    isTelevision(traits) -> AppInterface.Tv
    isCarScreen(traits) -> AppInterface.Car
    else -> AppInterface.Touch
}

/** 用户自己选的界面；认错设备时可以改 */
internal enum class InterfaceChoice(val storageKey: String, private val forced: AppInterface?) {
    Auto("auto", null),
    Touch("touch", AppInterface.Touch),
    Tv("tv", AppInterface.Tv),
    Car("car", AppInterface.Car);

    fun resolve(detected: AppInterface): AppInterface = forced ?: detected

    companion object {
        fun fromStorage(key: String?): InterfaceChoice = entries.firstOrNull { it.storageKey == key } ?: Auto
    }
}

/**
 * 界面的选择
 *
 * 首帧之前就要知道画哪一套，所以用能同步读的 SharedPreferences。
 * 它只描述这台设备，不进同步和配置导出
 */
internal object DeviceInterface {
    private const val PREFS = "device_interface"
    private const val KEY_CHOICE = "interface"
    private const val KEY_DRIVING = "driving"

    private val choiceState = MutableStateFlow<InterfaceChoice?>(null)

    fun choice(context: Context): StateFlow<InterfaceChoice?> {
        if (choiceState.value == null) choiceState.compareAndSet(null, read(context))
        return choiceState.asStateFlow()
    }

    fun chosen(context: Context): InterfaceChoice = choice(context).value ?: InterfaceChoice.Auto

    fun choose(context: Context, choice: InterfaceChoice) {
        prefs(context).edit { putString(KEY_CHOICE, choice.storageKey) }
        choiceState.value = choice
    }

    /** 用户自己打开了车机界面的驾驶模式 */
    fun drivesByChoice(context: Context): Boolean = prefs(context).getBoolean(KEY_DRIVING, false)

    fun chooseDriving(context: Context, on: Boolean) = prefs(context).edit { putBoolean(KEY_DRIVING, on) }

    private fun read(context: Context) = InterfaceChoice.fromStorage(prefs(context).getString(KEY_CHOICE, null))

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** 现在该画哪一套界面；在设置里改了马上换过去 */
@Composable
internal fun rememberAppInterface(): AppInterface {
    val context = LocalContext.current
    val choice by DeviceInterface.choice(context).collectAsStateWithLifecycle()
    // 插上车载底座这类变化不会重建页面，界面类型变了要重新认一次
    val configuration = LocalConfiguration.current
    val uiModeType = configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
    val detected = remember(context, uiModeType, configuration.touchscreen) { defaultInterface(readDeviceTraits(context)) }
    return (choice ?: InterfaceChoice.Auto).resolve(detected)
}

/**
 * 按哪类设备排版
 *
 * 横着装的小屏多半是不上报车载模式的第三方车机，和车机一样用侧栏，返回时也不会等一次不会发生的转屏
 */
internal fun layoutUiMode(uiMode: Int, smallestScreenWidthDp: Int, landscapeDevice: Boolean): Int =
    if (landscapeDevice && smallestScreenWidthDp < PHONE_SMALLEST_SCREEN_WIDTH_DP) {
        uiMode and Configuration.UI_MODE_TYPE_MASK.inv() or Configuration.UI_MODE_TYPE_CAR
    } else {
        uiMode
    }

@Composable
internal fun rememberLayoutUiMode(): Int {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        layoutUiMode(configuration.uiMode, configuration.smallestScreenWidthDp, context.isLandscapeDevice())
    }
}
