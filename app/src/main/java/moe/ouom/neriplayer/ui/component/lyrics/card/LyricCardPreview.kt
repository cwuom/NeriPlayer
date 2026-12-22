package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardRatio
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardTheme

/** 版式缩略图用的宽度，正好够看清排版。 */
private const val ThumbnailWidth = 216

/** 图片排队画，一次只画一张，拖滑块时不会占满处理器。 */
private val cardDispatcher = Dispatchers.Default.limitedParallelism(1)

@Composable
internal fun rememberLyricCardAssets(picture: Any?): State<LyricCardAssets?> {
    val context = LocalContext.current.applicationContext
    return produceState<LyricCardAssets?>(initialValue = null, context, picture) {
        value = withContext(Dispatchers.IO) { loadLyricCardAssets(context, picture) }
    }
}

/**
 * 跟着样式重画的预览。拖滑块时每次都画最新的样式，来不及画的中间值直接跳过；
 * 新图画好之前一直显示上一张，不会闪白。
 */
@Composable
internal fun rememberLyricCard(
    content: LyricCardContent,
    style: LyricCardStyle,
    assets: LyricCardAssets?,
    widthPx: Int
): State<RenderedLyricCard?> {
    val card = remember { mutableStateOf<RenderedLyricCard?>(null) }
    val latest = rememberUpdatedState(content to style)
    LaunchedEffect(assets, widthPx) {
        val loaded = assets ?: return@LaunchedEffect
        snapshotFlow { latest.value }.conflate().collect { (nextContent, nextStyle) ->
            drawCard(nextContent, nextStyle, loaded, widthPx)?.let { card.value = it }
        }
    }
    return card
}

/** 每种版式一张小样，用的是同一首歌和同一套颜色。 */
@Composable
internal fun rememberLyricCardThumbnails(
    content: LyricCardContent,
    style: LyricCardStyle,
    assets: LyricCardAssets?
): Map<LyricCardTheme, Bitmap> {
    val sample = remember(content) { content.copy(lines = content.lines.take(1)) }
    val plain = LyricCardStyle(ratio = LyricCardRatio.PORTRAIT, colorHex = style.colorHex, showBrand = false)
    val thumbnails = remember { mutableStateOf(emptyMap<LyricCardTheme, Bitmap>()) }
    LaunchedEffect(sample, plain, assets) {
        val loaded = assets ?: return@LaunchedEffect
        LyricCardTheme.entries.forEach { theme ->
            drawCard(sample, plain.withTheme(theme), loaded, ThumbnailWidth)?.let { thumbnails.value += theme to it.bitmap }
        }
    }
    return thumbnails.value
}

internal suspend fun drawCard(
    content: LyricCardContent,
    style: LyricCardStyle,
    assets: LyricCardAssets,
    widthPx: Int
): RenderedLyricCard? = withContext(cardDispatcher) {
    runCatching { renderLyricCard(content, style, assets, widthPx) }
        .logFailure("LyricCard") { "Render lyric card failed: theme=${style.theme.id}, lines=${content.lines.size}" }
        .getOrNull()
}
