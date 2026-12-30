package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

private val CoverRing = 2.dp
private val CoverCorner = 10.dp
private val CoverDrop = 12.dp
private const val COVER_REST_SCALE = 0.55f
private const val COVER_STAGGER_MS = 45

/** 叠放着的一张封面。取消选中或被新的挤出去以后先淡出，再从叠放里拿掉 */
@Stable
private class StackedCover(val key: String, song: SongItem, val delayMs: Int) {
    var song by mutableStateOf(song)
    var slot by mutableIntStateOf(0)
    var leaving by mutableStateOf(false)
    val presence = Animatable(0f)
}

@Stable
private class CoverStackState {
    val covers = mutableStateListOf<StackedCover>()

    fun show(songs: List<SongItem>) {
        val wanted = songs.associateBy { it.stableKey() }
        covers.forEach { cover -> cover.leaving = cover.key !in wanted }
        var arriving = 0
        wanted.entries.forEachIndexed { slot, (key, song) ->
            val cover = covers.firstOrNull { it.key == key }
                ?: StackedCover(key, song, arriving++ * COVER_STAGGER_MS).also(covers::add)
            cover.song = song
            cover.slot = slot
        }
    }
}

/**
 * 最近选中的几首歌的封面，后选的压在前面。[songs] 越靠后越新，[ring] 是托盘的底色，用来隔开相叠的两张
 *
 * 托盘是玻璃时没有底色，[ring] 传 null，那一圈改成擦掉，外面要有自己的图层
 */
@Composable
internal fun SelectionCoverStack(songs: List<SongItem>, ring: Color?, modifier: Modifier = Modifier) {
    val stack = remember { CoverStackState() }
    LaunchedEffect(songs) { stack.show(songs) }
    // 顶栏已经报出选了多少首，封面只是给眼睛看的
    Box(modifier.clearAndSetSemantics {}, contentAlignment = Alignment.CenterStart) {
        stack.covers.forEach { cover ->
            key(cover.key) { StackedCoverTile(cover, ring) { stack.covers.remove(cover) } }
        }
    }
}

@Composable
private fun StackedCoverTile(cover: StackedCover, ring: Color?, onGone: () -> Unit) {
    val x by animateDpAsState(SelectionCoverStep * cover.slot, NeriMotion.smooth(), label = "selection-cover-slot")
    LaunchedEffect(cover.leaving) {
        if (cover.leaving) {
            cover.presence.animateTo(0f, NeriMotion.snappy())
            onGone()
        } else {
            delay(cover.delayMs.milliseconds)
            cover.presence.animateTo(1f, NeriMotion.bouncy())
        }
    }
    Box(
        Modifier
            .zIndex(if (cover.leaving) -1f else cover.slot.toFloat())
            .offset { IntOffset(x.roundToPx(), 0) }
            .graphicsLayer {
                val presence = cover.presence.value
                val scale = lerp(COVER_REST_SCALE, 1f, presence)
                scaleX = scale
                scaleY = scale
                translationY = (1f - presence) * CoverDrop.toPx() * if (cover.leaving) 1f else -1f
            }
            .size(SelectionCoverSize)
            .ringBehind(ring, neriRoundedShape(CoverCorner + CoverRing)) { cover.presence.value.coerceIn(0f, 1f) }
            .graphicsLayer { alpha = cover.presence.value.coerceIn(0f, 1f) }
            .padding(CoverRing)
            .clip(neriRoundedShape(CoverCorner))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        CoverImage(cover.song)
    }
}

/** 用 [color] 盖住下面几张封面在 [shape] 里的部分，null 是擦掉。[amount] 跟着封面一起淡入淡出 */
private fun Modifier.ringBehind(color: Color?, shape: Shape, amount: () -> Float): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val blend = if (color == null) BlendMode.DstOut else BlendMode.SrcOver
    onDrawBehind { drawOutline(outline, color ?: Color.Black, alpha = amount(), blendMode = blend) }
}

@Composable
private fun CoverImage(song: SongItem) {
    val context = LocalContext.current
    val coverUrl = rememberSongDisplayCoverUrl(song)
    val sizePx = with(LocalDensity.current) { SelectionCoverSize.roundToPx() }
    Icon(
        imageVector = Icons.Rounded.MusicNote,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier.size(18.dp)
    )
    if (coverUrl != null) {
        AsyncImage(
            model = remember(context, coverUrl, sizePx) { offlineCachedImageRequest(context, coverUrl, sizePx = sizePx) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}
