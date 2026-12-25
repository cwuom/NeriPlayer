package moe.ouom.neriplayer.ui.tv.component

import android.app.ActivityManager
import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.playback.visual.nowPlayingBlurImageRequest

/** 焦点停在哪张封面上，背景就换成它的颜色 */
@Stable
internal class TvAmbience {
    var cover by mutableStateOf<String?>(null)
        private set

    fun show(url: String?) {
        if (!url.isNullOrBlank()) cover = url
    }
}

/** 车机上不换背景，所以默认没有 */
internal val LocalTvAmbience = staticCompositionLocalOf<TvAmbience?> { null }

/** 焦点快速划过去时不换，停住了才换 */
private const val SettleMillis = 350L
private const val FadeMillis = 600
private const val Blur = 24f
private const val SizePx = 256

/** 内存小的盒子不加载背景图，只留底色 */
internal fun tvAmbienceSupported(context: Context): Boolean =
    context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true

@Composable
internal fun TvBackdrop(ambience: TvAmbience, fallback: String?, offlineMode: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val background = MaterialTheme.colorScheme.background
    val wanted = ambience.cover ?: fallback
    var shown by remember { mutableStateOf(wanted) }
    LaunchedEffect(wanted) {
        if (shown != null) delay(SettleMillis)
        shown = wanted
    }
    Box(modifier.fillMaxSize()) {
        Crossfade(shown, animationSpec = tween(FadeMillis), label = "tv_backdrop") { url ->
            if (url != null) AsyncImage(
                model = remember(url, offlineMode) {
                    nowPlayingBlurImageRequest(context, url, Blur, SizePx, assetVersion = "tv", offlineMode = offlineMode).build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.5f,
                modifier = Modifier.fillMaxSize()
            )
        }
        // 左边和下面压暗，字和卡片放在上面都看得清
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to background.copy(alpha = 0.86f), 0.7f to background.copy(alpha = 0.35f), 1f to background.copy(alpha = 0.5f))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to background.copy(alpha = 0.2f), 0.55f to background.copy(alpha = 0.55f), 1f to background)))
    }
}
