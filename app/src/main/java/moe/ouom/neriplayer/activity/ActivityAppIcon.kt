package moe.ouom.neriplayer.activity

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.annotation.StyleRes
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.appicon.AppIconArtwork
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.core.appicon.LauncherIconEntries

private const val RECENTS_ICON_PX = 192

/** 重开主界面时留给新实例的界面状态，只在本进程里用一次 */
private var handedOverState: Bundle? = null

internal fun takeHandedOverState(): Bundle? = handedOverState.also { handedOverState = null }

/**
 * 桌面入口、启动页和最近任务的图标都要经过 Activity 更新，首次收集时顺便校正桌面入口
 *
 * @param justReopened 当前实例刚由 [reopenInOwnTask] 打开，不再重开第二次
 * @param saveState 取出当前界面状态，重开后停在原来的页面
 */
internal fun ComponentActivity.followAppIcon(justReopened: Boolean, saveState: () -> Bundle) {
    lifecycleScope.launch {
        var canReopen = !justReopened
        AppIconStore.selection(this@followAppIcon).collect { selection ->
            applyRecentsIcon(selection)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) applySplashIcon(selection)
            val switching = withContext(Dispatchers.IO) { LauncherIconEntries.needsSwitch(applicationContext, selection.preset) }
            if (switching && canReopen && selection.preset != AppIconPreset.CLASSIC && isTaskOwnedByClassicEntry()) {
                withResumed { reopenInOwnTask(saveState()) }
                return@collect
            }
            canReopen = true
            if (switching) withContext(Dispatchers.IO) { LauncherIconEntries.apply(applicationContext, selection.preset) }
        }
    }
}

/**
 * 从桌面打开时，任务会一直记着当时的入口组件，之后再启动什么都换不掉。默认入口只能用 DISABLED 停用，
 * 系统见到它被停用就把记在它名下的任务一起移除，界面会直接消失。其余入口停用时回到清单默认状态，不受影响
 */
private fun Activity.isTaskOwnedByClassicEntry(): Boolean {
    val classicEntry = LauncherIconEntries.componentClassName(AppIconPreset.CLASSIC)
    return getSystemService(ActivityManager::class.java).appTasks.any {
        it.taskInfo?.baseIntent?.component?.className == classicEntry
    }
}

/** 把主界面搬进一个记在自己名下的新任务，旧任务随后跟着旧入口一起被系统清掉 */
private fun Activity.reopenInOwnTask(state: Bundle) {
    handedOverState = state
    startActivity(
        Intent(this, AppHostActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
    )
    finish()
}

// 只有这个旧构造器能传位图，新的 Builder 只收资源编号，放不下自选图片
@Suppress("DEPRECATION")
private fun Activity.applyRecentsIcon(selection: AppIconSelection) {
    val icon = if (selection.isClassic) null else AppIconArtwork.maskedBitmap(this, RECENTS_ICON_PX, selection)
    setTaskDescription(ActivityManager.TaskDescription(getString(CoreCommonR.string.app_name), icon))
}

/** 系统会记住这个主题，从下一次冷启动开始生效 */
@RequiresApi(Build.VERSION_CODES.S)
private fun Activity.applySplashIcon(selection: AppIconSelection) {
    splashScreen.setSplashScreenTheme(splashThemeRes(selection))
}

/** 返回 0 表示沿用清单里的启动主题 */
@StyleRes
internal fun splashThemeRes(selection: AppIconSelection): Int = when {
    selection.activeCustomImage != null -> R.style.Theme_NeriPlayer_Starting_Custom
    else -> when (selection.preset) {
        AppIconPreset.CLASSIC -> 0
        AppIconPreset.SAKURA -> R.style.Theme_NeriPlayer_Starting_Sakura
        AppIconPreset.MINIMAL -> R.style.Theme_NeriPlayer_Starting_Minimal
        AppIconPreset.WAVE -> R.style.Theme_NeriPlayer_Starting_Wave
        AppIconPreset.RIBBON -> R.style.Theme_NeriPlayer_Starting_Ribbon
        AppIconPreset.GOLD -> R.style.Theme_NeriPlayer_Starting_Gold
        AppIconPreset.VINYL -> R.style.Theme_NeriPlayer_Starting_Vinyl
        AppIconPreset.CASSETTE -> R.style.Theme_NeriPlayer_Starting_Cassette
        AppIconPreset.INK -> R.style.Theme_NeriPlayer_Starting_Ink
    }
}
