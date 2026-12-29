package moe.ouom.neriplayer.ui.playback.gesture

import android.graphics.Matrix
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.tan
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import moe.ouom.neriplayer.mod.ui.CoverMotion
import moe.ouom.neriplayer.mod.ui.CoverPose

/**
 * 封面像立在一个转台的边上：离开中间的那张向外转过去，变小、变暗、退到远处；另一张从远处转过来，越近越大
 *
 * 快到旁边时才淡出，停着时只看得见中间这一张
 */
internal val TurntableMotion = CoverMotion(
    ModCoverMotion(
        stiffness = 240f, damping = 0.8f,
        poses = listOf(
            ModCoverPose(0.5f, x = 0.485f, scale = 0.84f, rotateY = 34f),
            ModCoverPose(0.72f, x = 0.715f, scale = 0.75f, rotateY = 46f),
            ModCoverPose(0.95f, x = 0.95f, scale = 0.67f, rotateY = 56f, alpha = 0f),
            ModCoverPose(1f, x = 1f, scale = 0.66f, rotateY = 58f, alpha = 0f)
        )
    )
)

/** 镜头离封面有几个封面边长那么远。按边长算，手机和平板上的透视才一样 */
internal const val DEPTH_CAMERA = 2.7f

private val Thickness = 9.dp

/** 框转开时图在里面往回走，像隔着窗户看。图同时放大一点点，边上才不会露馅 */
private const val PARALLAX = 0.07f
private const val PRESS_PARALLAX = 0.02f

/**
 * 封面不是一张纸：转开以后看得到靠近中间的那条侧面，上面接着封面边上的颜色，像绷好的画布
 *
 * [picture] 还没有图时用 [color]。停着时什么也不画
 */
@Composable
internal fun Modifier.coverThickness(deck: CoverDeck, index: Int, corner: Dp, color: Color, picture: () -> ImageBitmap?): Modifier {
    if (!deck.deep) return this
    val pose = remember { CoverPose() }
    return drawWithCache {
        val radius = CornerRadius(corner.toPx())
        val paint = picture()?.let { stretchedEdges(it, size) } ?: SolidColor(color)
        val shade = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.30f), Color.Black.copy(alpha = 0.58f)))
        // 封面淡出时是半透明的，正面后头不能再垫着一张图。往里让一点点，接缝才不会透光
        val face = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size).deflate(1f), radius)) }
        onDrawBehind {
            deck.poseOf(index, pose)
            if (pose.rotateX == 0f && pose.rotateY == 0f) return@onDrawBehind
            val side = Thickness.toPx() * tan(pose.rotateY * RADIANS)
            val edge = -Thickness.toPx() * tan(pose.rotateX * RADIANS)
            val from = Offset(minOf(-side, 0f), minOf(-edge, 0f))
            val whole = Size(size.width + abs(side), size.height + abs(edge))
            clipPath(face, ClipOp.Difference) {
                drawRoundRect(paint, from, whole, radius)
                drawRoundRect(shade, from, whole, radius)
            }
        }
    }
}

/** 和封面图对得上的画笔，图外面接着边上那一排像素 */
private fun stretchedEdges(picture: ImageBitmap, size: Size): Brush = object : ShaderBrush() {
    override fun createShader(size: Size) = shader

    private val shader = ImageShader(picture).apply {
        val zoom = maxOf(size.width / picture.width, size.height / picture.height)
        setLocalMatrix(
            Matrix().apply {
                setScale(zoom, zoom)
                postTranslate((size.width - picture.width * zoom) / 2f, (size.height - picture.height * zoom) / 2f)
            }
        )
    }
}

/** 光照在封面上：转开的那一边暗下去，转的时候有一道光扫过，按住时翘起来的地方亮一点。停着时什么也不画 */
@Composable
internal fun Modifier.coverLight(deck: CoverDeck, index: Int): Modifier = if (!deck.deep) this else drawWithCache {
    val shade = Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.08f), Color.Black.copy(alpha = 0.78f)))
    val sheen = sheenBrush()
    val glow = Brush.radialGradient(listOf(Color.White, Color.Transparent), Offset.Zero, size.width * 0.9f)
    onDrawWithContent {
        drawContent()
        val at = index - deck.scroll
        if (at != 0f) scale(if (at > 0f) 1f else -1f, 1f) { drawTurnLight(abs(at).coerceAtMost(1f), shade, sheen) }
        if (deck.grip.pressed != 0f) drawPressLight(deck.grip.lean, glow)
    }
}.graphicsLayer {
    val at = (index - deck.scroll).coerceIn(-1f, 1f)
    val lean = deck.grip.lean
    scaleX = 1f + 2f * PARALLAX * abs(at) + 2f * PRESS_PARALLAX * abs(deck.grip.pressed)
    scaleY = scaleX
    translationX = -(PARALLAX * at + PRESS_PARALLAX * lean.x) * size.width
    translationY = -PRESS_PARALLAX * lean.y * size.height
}

private fun CacheDrawScope.sheenBrush(): Brush {
    val width = size.width * 0.62f
    return Brush.linearGradient(
        0f to Color.Transparent, 0.3f to Color.White.copy(alpha = 0.3f), 0.5f to Color.White, 0.7f to Color.White.copy(alpha = 0.3f), 1f to Color.Transparent,
        start = Offset.Zero, end = Offset(width, width * 0.36f)
    )
}

/** 按右边那张画，左边的封面照镜子。[away] 是离开中间多远 */
private fun DrawScope.drawTurnLight(away: Float, shade: Brush, sheen: Brush) {
    drawRect(shade, alpha = sin(away * PI.toFloat() / 2f))
    translate(size.width * (1.1f - 1.7f * away)) {
        drawRect(sheen, Offset(-size.width * 2f, 0f), Size(size.width * 5f, size.height), alpha = 0.24f * sin(away * PI.toFloat()))
    }
}

private fun DrawScope.drawPressLight(lean: Offset, glow: Brush) {
    val lifted = Offset(size.width * (0.5f - 0.6f * lean.x), size.height * (0.5f - 0.6f * lean.y))
    translate(lifted.x, lifted.y) {
        drawRect(glow, -lifted, size, alpha = (0.20f * lean.getDistance()).coerceAtMost(0.24f))
    }
}

private const val RADIANS = (PI / 180.0).toFloat()
