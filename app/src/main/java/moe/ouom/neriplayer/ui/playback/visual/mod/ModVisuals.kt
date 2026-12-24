package moe.ouom.neriplayer.ui.playback.visual.mod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import moe.ouom.neriplayer.mod.ui.OwnedIcon
import moe.ouom.neriplayer.ui.playback.gesture.LocalModGestures
import moe.ouom.neriplayer.ui.playback.gesture.rememberModGestures
import moe.ouom.neriplayer.ui.screen.mod.place.LocalModMenu
import moe.ouom.neriplayer.ui.screen.mod.place.rememberModMenu

/** 效果的试运行、通过与停用都汇报到这里 */
internal interface ModEffectWatch {
    /** 返回 false 时没能记下这次试运行，不要显示。返回 true 以后，不画了要 [finish] 一次，`passed` 为 false */
    suspend fun begin(effect: OwnedEffect): Boolean
    fun finish(effect: OwnedEffect, passed: Boolean)
    fun stop(effect: OwnedEffect, reason: String)
}

internal class ModVisuals(
    val appearance: ModAppearance, val watch: ModEffectWatch, val icons: Map<String, ModIconArt> = emptyMap()
)

/** 没有模组在改外观时，读到的是空的外观，各处都直接走原来的绘制路径 */
internal val LocalModVisuals = compositionLocalOf<ModVisuals?> { null }

/** 歌曲菜单从这里取模组加的操作，界面单独拿出来测试时没有 */
internal val LocalSongMenuMods = staticCompositionLocalOf<AppMods?> { null }

/** 应用主界面的最外层。免责声明、启动引导和安全模式在它外面，模组改不到那些文字 */
@Composable
internal fun ModContentHost(mods: AppMods = AppContainer.mods, content: @Composable () -> Unit) {
    val manager = mods.manager
    val appearance by manager.appearance.collectAsStateWithLifecycle()
    val visuals = remember(manager, appearance) {
        ModVisuals(appearance, ManagedEffectWatch(manager), iconArt(appearance.icons, manager::reportIcon))
    }
    LifecycleResumeEffect(manager) {
        // 零点以后仍停在前台的情况很少见，回到前台时再看一次日期就够了
        manager.refreshToday()
        onPauseOrDispose {}
    }
    // 播放时不写磁盘，等应用退到后台再把要留下的那一小部分写进去
    LifecycleStartEffect(manager) { onStopOrDispose { manager.traces.saveAll() } }
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    LaunchedEffect(manager, language) { manager.refreshLanguage() }
    val texts = remember(appearance.texts, language) { appearance.texts(language) }
    val original = LocalResources.current
    val resources = remember(original, texts) { if (texts.isEmpty()) original else ModTextResources(original, texts) }
    CompositionLocalProvider(
        LocalModVisuals provides visuals,
        LocalSongMenuMods provides mods,
        LocalModGestures provides rememberModGestures(mods),
        LocalModMenu provides rememberModMenu(mods),
        LocalModTextResources provides resources,
        // 弹窗会换掉平台 Context，与应用入口一样按读取时的值计算，替换后的文字在弹窗里也有效
        LocalResources providesComputed { LocalModTextResources.currentValue ?: original },
        content = content
    )
}

/** 画不出来的图标直接跳过，应用自己的图标还在 */
internal fun iconArt(
    icons: Map<String, OwnedIcon>, report: (modId: String, slot: String, reason: String) -> Unit
): Map<String, ModIconArt> = buildMap {
    for ((slot, owned) in icons) {
        try {
            put(slot, ModIconArt(owned.icon))
        } catch (error: IllegalArgumentException) {
            report(owned.modId, slot, error.message.orEmpty())
        }
    }
}

private class ManagedEffectWatch(private val manager: ModManager) : ModEffectWatch {
    override suspend fun begin(effect: OwnedEffect) = manager.beginEffectTrial(effect)
    override fun finish(effect: OwnedEffect, passed: Boolean) = manager.finishEffectTrial(effect, passed)
    override fun stop(effect: OwnedEffect, reason: String) = manager.stopEffect(effect, reason)
}
