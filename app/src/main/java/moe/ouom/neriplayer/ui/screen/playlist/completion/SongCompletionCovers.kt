package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import moe.ouom.neriplayer.R as AppR

/** 只留最上面的一张和它盖住的那一张；[turn] 让换回来的封面也重新盖一次 */
internal class CoverLayers {
    data class Layer(val cover: String?, val turn: Int)

    var shown: List<Layer> = emptyList()
        private set

    fun show(cover: String?) {
        val top = shown.lastOrNull()
        if (top == null || top.cover != cover) shown = listOfNotNull(top, Layer(cover, (top?.turn ?: 0) + 1))
    }

    /** 换成没有封面时没有东西盖上来，旧的要自己退掉 */
    fun isLeaving(layer: Layer): Boolean = !layer.cover.isNullOrBlank() && shown.last().cover.isNullOrBlank()
}

/** 有 [replacement] 就显示它，否则显示 [current]；换的时候旧封面垫在下面，新的加载好了才盖上来，中间不会露出空白 */
@Composable
internal fun CompletionCover(current: String?, replacement: String?, size: Dp, modifier: Modifier = Modifier, corner: Dp = 12.dp) {
    val layers = remember { CoverLayers() }
    layers.show(replacement ?: current)
    Box(
        modifier = modifier
            .size(size)
            .clip(neriRoundedShape(corner))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(size * 0.45f)
        )
        val covering = layers.shown.size > 1
        layers.shown.forEach { layer ->
            key(layer) {
                val leaving = layers.isLeaving(layer)
                val arrival = remember { Animatable(if (covering) 0f else 1f) }
                LaunchedEffect(leaving) { arrival.animateTo(if (leaving) 0f else 1f, NeriMotion.smooth()) }
                CoverImage(
                    layer.cover,
                    Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            val zoom = 1.18f - 0.18f * arrival.value
                            scaleX = zoom
                            scaleY = zoom
                            alpha = arrival.value.coerceIn(0f, 1f)
                        }
                )
            }
        }
    }
}

@Composable
private fun CoverImage(model: String?, modifier: Modifier) {
    if (model.isNullOrBlank()) return
    AsyncImage(
        model = offlineCachedImageRequest(context = LocalContext.current, data = model, sizePx = COVER_PIXELS),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
    )
}

internal fun SongItem.shownCover(): String? = displayCoverUrl() ?: coverUrl

/** 展开后把换封面前后摆在一起看 */
@Composable
internal fun CoverChange(current: String?, replacement: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(neriRoundedShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        CaptionedCover(current, null, stringResource(AppR.string.song_completion_cover_before))
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp)
        )
        CaptionedCover(null, replacement, stringResource(AppR.string.song_completion_cover_after))
    }
}

@Composable
private fun CaptionedCover(current: String?, replacement: String?, caption: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CompletionCover(current, replacement, size = 84.dp, corner = 14.dp)
        Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 做完以后，这次换好的封面一张张叠上来，最后落下一个勾 */
@Composable
internal fun FinishedCovers(covers: List<String>, modifier: Modifier = Modifier) {
    val overlap = 18.dp
    Row(modifier = modifier.padding(top = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(-overlap)) {
        covers.forEachIndexed { index, cover ->
            key(cover) {
                Arriving(order = index) {
                    Ringed(corner = 19.dp) { CompletionCover(current = cover, replacement = null, size = 68.dp, corner = 16.dp) }
                }
            }
        }
        Arriving(
            order = covers.size,
            modifier = Modifier
                .align(Alignment.Bottom)
                .offset(x = -(overlap / 2), y = 6.dp)
        ) { Ringed(corner = 17.dp) { DrawnCheck(checked = true, drawIn = true, size = 28.dp) } }
    }
}

/** 叠在一起时留一圈面板的底色，边界才分得清 */
@Composable
private fun Ringed(corner: Dp, content: @Composable () -> Unit) {
    Box(
        Modifier
            .background(MaterialTheme.colorScheme.surface, neriRoundedShape(corner))
            .padding(3.dp)
    ) { content() }
}

@Composable
private fun Arriving(order: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val arrival = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(ARRIVAL_STEP_MS * order)
        arrival.animateTo(1f, NeriMotion.bouncy())
    }
    Box(
        modifier.graphicsLayer {
            val shown = arrival.value
            alpha = (shown * 2f).coerceIn(0f, 1f)
            scaleX = 0.6f + 0.4f * shown
            scaleY = 0.6f + 0.4f * shown
            translationY = (1f - shown) * 28.dp.toPx()
        }
    ) { content() }
}

private const val COVER_PIXELS = 256
private const val ARRIVAL_STEP_MS = 70L
