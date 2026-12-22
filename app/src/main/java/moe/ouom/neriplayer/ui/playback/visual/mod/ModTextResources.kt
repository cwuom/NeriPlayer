package moe.ouom.neriplayer.ui.playback.visual.mod

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalResources
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.mod.ui.TextOverrides

internal val LocalModTextResources = compositionLocalOf<Resources?> { null }

/**
 * 按资源名替换界面文字，其余资源原样交给系统
 *
 * 资源编号每次打包都会变，名字不会，所以模组写名字。对不上的名字和占位符不一致的文字直接忽略，
 * 应用更新后改了某条文字，最多是这一条恢复原样
 */
@Suppress("DEPRECATION")
internal class ModTextResources(
    val original: Resources,
    private val texts: Map<String, String>
) : Resources(original.assets, original.displayMetrics, original.configuration) {
    private val resolved = ConcurrentHashMap<Int, CharSequence>()

    override fun getText(id: Int): CharSequence = resolved[id] ?: resolve(id).also { resolved[id] = it }

    private fun resolve(id: Int): CharSequence {
        val text = original.getText(id)
        val name = original.getResourceEntryName(id)
        val replacement = texts[name]?.takeUnless { TextOverrides.isProtected(name) } ?: return text
        return if (TextOverrides.isUsable(text.toString(), replacement)) replacement else text
    }
}

/** 模组管理相关的界面包在这里面，权限说明里引用到的任何文字都是应用自己的 */
@Composable
internal fun OriginalAppText(content: @Composable () -> Unit) {
    val current = LocalResources.current
    val original = (current as? ModTextResources)?.original ?: current
    CompositionLocalProvider(
        LocalModTextResources provides original,
        LocalResources providesComputed { LocalModTextResources.currentValue ?: original },
        content = content
    )
}
