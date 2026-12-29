package moe.ouom.neriplayer.ui.theme

import android.content.Context
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.util.media.CoverArtColorCache

/** 页面里的一部分换成 [coverUrl] 的配色，取不到颜色时就是当前主题；明暗和外观跟着当前主题走 */
@Composable
internal fun CoverTintedTheme(coverUrl: String?, content: @Composable () -> Unit) {
    val base = LocalNeriTargetColorScheme.current
    val isDark = base.surface.luminance() < 0.5f
    val clean = NeriDesign.isClean
    val context = LocalContext.current
    val tinted by produceState<ColorScheme?>(initialValue = null, coverUrl, isDark, clean) {
        value = coverUrl?.let { coverScheme(context, it, isDark, clean) }
    }
    val target = tinted ?: base
    // MaterialTheme 会换回自己的按压效果，外面的要接着用
    val indication = LocalIndication.current
    CompositionLocalProvider(LocalNeriTargetColorScheme provides target) {
        MaterialTheme(
            colorScheme = animateColorScheme(target, isDark) { false },
            shapes = MaterialTheme.shapes,
            typography = MaterialTheme.typography
        ) {
            CompositionLocalProvider(LocalIndication provides indication, content = content)
        }
    }
}

/** 算一套配色在慢的手机上要好几帧的时间，不能放在画面线程上 */
private suspend fun coverScheme(context: Context, coverUrl: String, isDark: Boolean, clean: Boolean): ColorScheme? {
    val sample = CoverArtColorCache.getOrLoad(context, coverUrl) ?: return null
    return withContext(Dispatchers.Default) {
        val seed = seedColorOf(biasCoverSeedTowardBlue(sample.seedHex))
        val scheme = dynamicColorScheme(
            seedColor = seed,
            isDark = isDark,
            style = resolveSeedPaletteStyle(seed, PaletteStyle.TonalSpot)
        )
        if (clean) cleanColorScheme(scheme, isDark) else scheme
    }
}
