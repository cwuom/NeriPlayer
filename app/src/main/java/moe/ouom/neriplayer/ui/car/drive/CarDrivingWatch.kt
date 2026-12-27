package moe.ouom.neriplayer.ui.car.drive

import android.car.Car
import android.car.drivingstate.CarUxRestrictionsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import moe.ouom.neriplayer.common.logging.NPLogger

private const val TAG = "CarDrivingWatch"

/**
 * 跟着车辆状态走，[onChange] 在主线程上收到车有没有在动
 *
 * 只有原生车机系统（Android Automotive）有这个信号，不需要权限。别的设备返回空，由用户自己打开驾驶模式
 */
internal fun watchCarDriving(context: Context, onChange: (Boolean) -> Unit): AutoCloseable? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return null
    return try {
        CarDrivingWatch(context, onChange)
    } catch (error: RuntimeException) {
        NPLogger.w(TAG, "driving state unavailable", error)
        null
    } catch (error: LinkageError) {
        // 有的改装系统报了车载特性，却没有带上车辆服务的类库
        NPLogger.w(TAG, "car library missing", error)
        null
    }
}

/** 系统按车速、挡位和这块屏幕给谁看，决定现在要不要减少操作；副驾和后排的屏幕不受影响 */
@RequiresApi(Build.VERSION_CODES.R)
private class CarDrivingWatch(context: Context, private val onChange: (Boolean) -> Unit) : AutoCloseable {
    private var restrictions: CarUxRestrictionsManager? = null
    private val car: Car? = Car.createCar(context, Handler(Looper.getMainLooper()), Car.CAR_WAIT_TIMEOUT_DO_NOT_WAIT, ::onService)

    /** 车辆服务重启时会先断开再连上，断开那一会儿保持原来的状态 */
    private fun onService(car: Car, ready: Boolean) {
        restrictions = null
        if (!ready) return
        val manager = car.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE) as? CarUxRestrictionsManager ?: return
        restrictions = manager
        manager.registerListener { onChange(it.isRequiresDistractionOptimization) }
        manager.currentCarUxRestrictions?.let { onChange(it.isRequiresDistractionOptimization) }
    }

    override fun close() {
        restrictions?.unregisterListener()
        restrictions = null
        car?.disconnect()
    }
}
