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
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.appicon.AppIconArtwork
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.core.appicon.LauncherIconEntries
import moe.ouom.neriplayer.ui.feedback.AppFeedback

private const val RECENTS_ICON_PX = 192
private const val TASK_CLAIM_TIMEOUT_MS = 1_000L
private const val TASK_CLAIM_CHECK_MS = 16L

/** 重开主界面时留给新实例的界面状态，只在本进程里用一次 */
internal object AppIconHandover {
    private const val EXTRA_TOKEN = "moe.ouom.neriplayer.extra.APP_ICON_HANDOVER"

    /** 分屏时可能有两个主界面先后重开，各自的状态按令牌分开放 */
    private val pending = mutableMapOf<String, Bundle>()

    /** 把领取用的令牌写进打开新实例的 [intent] */
    fun offer(intent: Intent, state: Bundle) {
        val token = UUID.randomUUID().toString()
        intent.putExtra(EXTRA_TOKEN, token)
        pending[token] = state
    }

    /** 凭令牌领取，同时从别处打开的主界面领不走 */
    fun take(intent: Intent?): Bundle? = intent?.getStringExtra(EXTRA_TOKEN)?.let(pending::remove)
}

/**
 * 桌面入口、启动页和最近任务的图标都要经过 Activity 更新，首次收集时顺便校正桌面入口
 *
 * @param justReopened 当前实例刚由 [reopenInOwnTask] 打开，不再重开第二次
 * @param finishPendingWork 重开会结束当前实例，先等它手上的工作做完
 * @param saveState 取出当前界面状态，重开后停在原来的页面
 */
internal fun ComponentActivity.followAppIcon(
    justReopened: Boolean,
    finishPendingWork: suspend () -> Unit,
    saveState: () -> Bundle
) {
    lifecycleScope.launch {
        var canReopen = !justReopened
        // 只在用户刚换过图标时提示失败，启动时的校正失败了不打扰
        var chosenByUser = justReopened
        AppIconStore.selection(this@followAppIcon).collect { selection ->
            applyRecentsIcon(selection)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) applySplashIcon(selection)
            val switching = withContext(Dispatchers.IO) { LauncherIconEntries.needsSwitch(applicationContext, selection.preset) }
            val leavesClassicEntry = switching && canReopen && selection.preset != AppIconPreset.CLASSIC
            if (leavesClassicEntry && !claimTask()) {
                finishPendingWork()
                withResumed { reopenInOwnTask(saveState()) }
                return@collect
            }
            if (switching) switchLauncherEntry(selection.preset, reportFailure = chosenByUser)
            canReopen = true
            chosenByUser = true
        }
    }
}

private suspend fun Activity.switchLauncherEntry(preset: AppIconPreset, reportFailure: Boolean) {
    val switched = withContext(Dispatchers.IO) { LauncherIconEntries.apply(applicationContext, preset) }
    if (!switched && reportFailure) {
        AppFeedback.show(this, getString(R.string.app_icon_launcher_failed))
    }
}

/**
 * 从桌面打开时，任务会一直记着当时的入口组件，之后再启动什么都换不掉。默认入口只能用 DISABLED 停用，
 * 系统见到它被停用就把记在它名下的任务一起移除，界面会直接消失。其余入口停用时回到清单默认状态，不受影响
 */
private fun Activity.isOwnedByClassicEntry(): Boolean {
    val ownTask = getSystemService(ActivityManager::class.java).appTasks
        .mapNotNull { it.taskInfo }
        .firstOrNull { it.idCompat == taskId }
    return ownTask?.baseIntent?.component?.className == LauncherIconEntries.componentClassName(AppIconPreset.CLASSIC)
}

@Suppress("DEPRECATION")
private val ActivityManager.RecentTaskInfo.idCompat: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) taskId else id

/**
 * 让任务改记在主界面自己名下，成功后停用默认入口就不会带走它，用户看不出任何变化
 *
 * 带 CLEAR_TOP 和 SINGLE_TOP 再启动一次自己，系统不新建界面，只把任务记住的入口换成这次用的组件。
 * 没有照做的系统返回 false，由 [reopenInOwnTask] 兜底
 */
private suspend fun ComponentActivity.claimTask(): Boolean {
    if (!isOwnedByClassicEntry()) return true
    withResumed {
        startActivity(
            mainScreenIntent().addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        )
    }
    return withTimeoutOrNull(TASK_CLAIM_TIMEOUT_MS) {
        while (isOwnedByClassicEntry()) delay(TASK_CLAIM_CHECK_MS)
        true
    } ?: false
}

/** 不带数据的启动意图，主界面收到后没有要处理的内容 */
private fun Activity.mainScreenIntent(): Intent = Intent(this, AppHostActivity::class.java)
    .setAction(Intent.ACTION_MAIN)
    .addCategory(Intent.CATEGORY_LAUNCHER)

/** 把主界面搬进一个记在自己名下的新任务，旧任务随后跟着旧入口一起被系统清掉。界面会重建，看得出闪一下 */
private fun Activity.reopenInOwnTask(state: Bundle) {
    val intent = mainScreenIntent().addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
    )
    AppIconHandover.offer(intent, state)
    startActivity(intent)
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
