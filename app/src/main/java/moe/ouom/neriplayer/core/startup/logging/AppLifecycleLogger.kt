package moe.ouom.neriplayer.core.startup.logging

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import moe.ouom.neriplayer.common.logging.NPLogger

/** 页面重建、前后台切换和内存告警，和播放、下载日志对照才能判断问题是不是由它们引起 */
internal object AppLifecycleLogger : Application.ActivityLifecycleCallbacks, ComponentCallbacks2 {
    private const val TAG = "AppLifecycle"
    private var startedActivities = 0
    private lateinit var app: Application

    fun register(application: Application) {
        app = application
        application.registerActivityLifecycleCallbacks(this)
        application.registerComponentCallbacks(this)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
        log(activity, "created, restored=${savedInstanceState != null}, action=${activity.intent?.action}")

    override fun onActivityStarted(activity: Activity) {
        startedActivities += 1
        if (startedActivities == 1) NPLogger.i(TAG, "App entered foreground")
    }

    override fun onActivityResumed(activity: Activity) = log(activity, "resumed")

    override fun onActivityPaused(activity: Activity) = log(activity, "paused")

    override fun onActivityStopped(activity: Activity) {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities == 0) NPLogger.i(TAG, "App entered background, ${describeMemory(app)}")
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) =
        log(activity, "destroyed, finishing=${activity.isFinishing}, recreating=${activity.isChangingConfigurations}")

    override fun onTrimMemory(level: Int) = NPLogger.w(TAG, "onTrimMemory level=$level, ${describeMemory(app)}")

    @Deprecated("Deprecated in ComponentCallbacks2")
    override fun onLowMemory() = NPLogger.w(TAG, "onLowMemory, ${describeMemory(app)}")

    override fun onConfigurationChanged(newConfig: Configuration) = NPLogger.i(TAG, "Configuration changed: $newConfig")

    private fun log(activity: Activity, event: String) =
        NPLogger.i(TAG, "${activity.javaClass.simpleName}@${Integer.toHexString(activity.hashCode())} $event")
}
