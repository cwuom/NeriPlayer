package moe.ouom.neriplayer.ui.car.drive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.util.platform.DeviceInterface

internal val LocalCarDriveMode = compositionLocalOf<CarDriveMode?> { null }

/**
 * 驾驶模式开没开
 *
 * 大多数后装车机不告诉应用车有没有在动，所以能手动打开，打开后重启应用也还在。
 * 原生车机系统会报告，车一动就自动打开并且退不出去
 */
@Stable
internal class CarDriveMode(chosen: Boolean, private val save: (Boolean) -> Unit) {
    var active by mutableStateOf(chosen)
        private set

    /** 车正在动 */
    var locked by mutableStateOf(false)
        private set
    private var chosen = chosen

    fun enter() {
        active = true
        choose(true)
    }

    fun leave() {
        if (locked) return
        active = false
        choose(false)
    }

    /**
     * 停下来以后留在驾驶模式里等人点退出，不然每个红灯界面都要换两次。
     * 停下时没在看这个界面（[watched] 为假）就直接换回去，下次打开是完整的
     */
    fun onDriving(driving: Boolean, watched: Boolean) {
        locked = driving
        if (driving) active = true
        else if (!watched) active = chosen
    }

    private fun choose(on: Boolean) {
        if (chosen == on) return
        chosen = on
        save(on)
    }
}

@Composable
internal fun rememberAppDriveMode(car: Boolean, watched: Boolean): CarDriveMode? =
    if (car) rememberCarDriveMode(watched) else null

@Composable
internal fun rememberCarDriveMode(watched: Boolean): CarDriveMode {
    val context = LocalContext.current
    val mode = remember(context) {
        CarDriveMode(DeviceInterface.drivesByChoice(context)) { DeviceInterface.chooseDriving(context, it) }
    }
    val watching by rememberUpdatedState(watched)
    DisposableEffect(mode, context) {
        val watch = watchCarDriving(context) { mode.onDriving(it, watching) }
        onDispose { watch?.close() }
    }
    return mode
}

/** 驾驶模式里不弹面板：开着的先关掉，之前点的操作这时才有结果的也不弹出来 */
@Composable
internal fun CarDriveClosesPanels(active: Boolean, panels: BigPanelState) = LaunchedEffect(active, panels) {
    if (active) snapshotFlow { panels.content }.collect { if (it != null) panels.close() }
}
