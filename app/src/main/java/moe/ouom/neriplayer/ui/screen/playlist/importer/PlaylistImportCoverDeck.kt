package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private const val DECK_SIZE = 4
private const val DECK_HOLD_MS = 460L
private const val DECK_TURN_MS = 480
private val deckCardSize = 142.dp

/**
 * 导入时是一叠逐张翻过的封面，导入完成后同一叠摊开成扇形。
 * 两个状态共用同样的卡片，所以中间没有切换，只有位置在变。
 */
@Composable
internal fun ImportCoverDeck(coverUrls: List<String?>, fanned: Boolean, modifier: Modifier = Modifier) {
    var top by remember { mutableIntStateOf(0) }
    val turn = remember { Animatable(0f) }
    LaunchedEffect(fanned) {
        suspend fun finishTurn() {
            turn.animateTo(1f, tween((DECK_TURN_MS * (1f - turn.value)).toInt(), easing = NeriMotion.SmoothInOut))
            top++
            turn.snapTo(0f)
        }
        // 完成的那一刻正好翻到一半，就先把这张翻完再摊开
        if (turn.value > 0f) finishTurn()
        while (!fanned && coverUrls.size > 1) {
            delay(DECK_HOLD_MS)
            finishTurn()
        }
    }
    Box(modifier = modifier.fillMaxWidth().height(212.dp), contentAlignment = Alignment.Center) {
        DeckGlow(visible = fanned)
        val cards = minOf(DECK_SIZE, coverUrls.size)
        for (slot in cards - 1 downTo 0) {
            val index = top + slot
            key(index) {
                DeckCard(
                    url = coverUrls[index % coverUrls.size],
                    slot = slot,
                    cards = cards,
                    turn = { turn.value },
                    fanned = fanned
                )
            }
        }
        DoneBadge(visible = fanned, modifier = Modifier.offset(x = if (cards == 2) 92.dp else 60.dp, y = 62.dp))
    }
}

@Composable
private fun DeckGlow(visible: Boolean) {
    val tint = MaterialTheme.colorScheme.primary
    val strength by animateFloatAsState(if (visible) 0.2f else 0.08f, tween(600), label = "playlist-import-deck-glow")
    Canvas(Modifier.size(300.dp)) {
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = strength), Color.Transparent)))
    }
}

/** 封面摊开之后弹出来，对勾随后画完 */
@Composable
private fun DoneBadge(visible: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val scale = remember { Animatable(0f) }
    val stroke = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        delay(260)
        launch {
            delay(150)
            stroke.animateTo(1f, tween(320, easing = NeriMotion.Emphasized))
        }
        scale.animateTo(1f, NeriMotion.bouncy())
    }
    Canvas(
        modifier.size(46.dp).graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
    ) {
        drawCircle(colors.background)
        drawCircle(colors.primary, radius = size.minDimension / 2f - 4.dp.toPx())
        inset(8.dp.toPx()) { drawImportCheckMark(colors.onPrimary, stroke.value) }
    }
}

@Composable
private fun DeckCard(url: String?, slot: Int, cards: Int, turn: () -> Float, fanned: Boolean) {
    // 外侧的卡片弹得稍软，摊开时有先后
    val spread = animateFloatAsState(
        targetValue = if (fanned) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 210f - slot * 35f),
        label = "playlist-import-fan"
    )
    val shape = RoundedCornerShape(26.dp)
    Box(
        modifier = Modifier.graphicsLayer {
            val pose = lerp(stackedPose(slot - turn()), fannedPose(slot, cards), spread.value)
            translationX = pose.x.dp.toPx()
            translationY = pose.y.dp.toPx()
            rotationZ = pose.rotation
            scaleX = pose.scale
            scaleY = pose.scale
            alpha = pose.alpha.coerceIn(0f, 1f)
            shadowElevation = 10.dp.toPx()
            this.shape = shape
            clip = true
        }
    ) {
        ImportCover(url = url, size = deckCardSize, shape = shape)
    }
}

/** 位移单位是 dp */
private class DeckPose(val x: Float, val y: Float, val rotation: Float, val scale: Float, val alpha: Float)

/** [depth] 为 0 是最上面一张，往下递增；小于 0 表示正在翻走 */
private fun stackedPose(depth: Float): DeckPose = if (depth < 0f) {
    DeckPose(x = depth * 190f, y = -depth * 10f, rotation = depth * 16f, scale = 1f + depth * 0.06f, alpha = 1f + depth)
} else {
    DeckPose(x = 0f, y = depth * -13f, rotation = 0f, scale = 1f - depth * 0.075f, alpha = DECK_SIZE - 1f - depth)
}

private fun fannedPose(slot: Int, cards: Int): DeckPose = when {
    // 只有两张时左右对称分开，否则重心会偏到一边
    cards == 2 && slot == 0 -> DeckPose(x = 34f, y = 0f, rotation = 4f, scale = 1f, alpha = 1f)
    cards == 2 -> DeckPose(x = -42f, y = 4f, rotation = -9f, scale = 0.9f, alpha = 1f)
    slot == 0 -> DeckPose(x = 0f, y = 0f, rotation = 0f, scale = 1f, alpha = 1f)
    slot == 1 -> DeckPose(x = -68f, y = 4f, rotation = -11f, scale = 0.88f, alpha = 1f)
    slot == 2 -> DeckPose(x = 68f, y = 4f, rotation = 11f, scale = 0.88f, alpha = 1f)
    else -> DeckPose(x = 0f, y = 0f, rotation = 0f, scale = 0.8f, alpha = 0f)
}

private fun lerp(from: DeckPose, to: DeckPose, fraction: Float) = DeckPose(
    x = lerp(from.x, to.x, fraction),
    y = lerp(from.y, to.y, fraction),
    rotation = lerp(from.rotation, to.rotation, fraction),
    scale = lerp(from.scale, to.scale, fraction),
    alpha = lerp(from.alpha.coerceIn(0f, 1f), to.alpha, fraction)
)
