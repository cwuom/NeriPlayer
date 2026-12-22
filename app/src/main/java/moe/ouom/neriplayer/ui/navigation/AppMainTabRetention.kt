package moe.ouom.neriplayer.ui.navigation

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.navigation.Destinations

private const val INTERACTION_QUIET_MS = 900L

/** 单个应用的堆上限低于这个值时，多留几页带封面的界面换不来流畅，只会更早触发回收 */
private const val MIN_MEMORY_CLASS_FOR_RETENTION_MB = 192

/** 底栏的四个页面都值得预先搭好；调试页只有开发者用，按需创建 */
private val PrewarmedMainTabs = listOf(
    Destinations.Home.route,
    Destinations.Library.route,
    Destinations.Explore.route,
    Destinations.Settings.route
)

/** [tabRoutes] 是导航里现在有的标签；首页的板块全关掉就没有首页，预先搭它只会白白联网取推荐 */
internal fun resolveMainTabRetention(
    lowRamDevice: Boolean,
    memoryClassMb: Int,
    tabRoutes: List<String> = PrewarmedMainTabs
): MainTabRetention =
    if (lowRamDevice || memoryClassMb < MIN_MEMORY_CLASS_FOR_RETENTION_MB) {
        MainTabRetention()
    } else {
        MainTabRetention(keepsHiddenPages = true, prewarmRoutes = PrewarmedMainTabs.filter(tabRoutes::contains))
    }

@Composable
internal fun rememberAppMainTabRetention(tabRoutes: List<String> = PrewarmedMainTabs): MainTabRetention {
    val context = LocalContext.current.applicationContext
    return remember(context, tabRoutes) {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        resolveMainTabRetention(activityManager.isLowRamDevice, activityManager.memoryClass, tabRoutes)
    }
}

/** 最近有没有碰过屏幕。空闲时才做的准备工作靠它避开滑动和惯性滚动 */
@Stable
internal class AppInteractionQuiet(private val now: () -> Long = SystemClock::uptimeMillis) {
    private var lastTouchAt = Long.MIN_VALUE / 2

    val observer: Modifier = Modifier.pointerInput(this) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial)
                markTouch()
            }
        }
    }

    fun markTouch() {
        lastTouchAt = now()
    }

    fun isQuiet(): Boolean = now() - lastTouchAt >= INTERACTION_QUIET_MS
}

/** 系统现在是不是还缺内存 */
internal fun systemMemoryCheck(context: Context): () -> Boolean {
    val activityManager = context.getSystemService(ActivityManager::class.java)
    return { ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo).lowMemory }
}

/** 系统吃紧时把看不见的标签页让出来；仅仅退到后台不算 */
internal class MainTabMemoryCallbacks(private val onPressure: () -> Unit) : ComponentCallbacks2 {
    override fun onTrimMemory(level: Int) {
        if (releasesHiddenMainTabs(level)) onPressure()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() = onPressure()
}

@Suppress("DEPRECATION")
internal fun releasesHiddenMainTabs(level: Int): Boolean =
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
