package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.theme.NeriMotion

// 下面的长度都以唱片直径为 1，原点在唱片外接正方形的左上角
/** 转轴在右上角的空当里，不占唱片以外的地方 */
private const val PIVOT_X = 0.91f
private const val PIVOT_Y = 0.07f

/** 唱臂朝正下方时，唱针相对转轴的位置：唱头往唱片里弯一点 */
private const val NEEDLE_X = -0.05f
private const val NEEDLE_Y = 0.614f
private const val BEND_Y = 0.505f

/** 第一圈和最后一圈声槽离圆心多远 */
private const val FIRST_GROOVE = 0.45f
private const val LAST_GROOVE = 0.355f

/** 抬起来放在唱片外面时，再往外摆这么多度。刚好离开唱片，手机上不会碰到屏幕边 */
private const val REST_SWING = -9.5f

/** 唱针移动得很慢，每十分之一度挪一下就够 */
private const val STEPS_PER_DEGREE = 10f

private const val ARM_LAYER = 2f
private const val SETTLE_DAMPING = 0.92f
private const val SETTLE_STIFFNESS = 95f

/** 让开要快，唱片已经在动了；放下可以慢慢来 */
private const val AWAY_STIFFNESS = 520f

/** 唱针落在离圆心 [radius] 远的声槽里时，唱臂从正下方往里转了多少度 */
internal fun vinylArmAngle(radius: Float): Float {
    val toCenter = hypot(PIVOT_X - 0.5f, 0.5f - PIVOT_Y)
    val arm = hypot(NEEDLE_X, NEEDLE_Y)
    val opening = acos(((toCenter * toCenter + arm * arm - radius * radius) / (2f * toCenter * arm)).coerceIn(-1f, 1f))
    val center = atan2(PIVOT_X - 0.5f, 0.5f - PIVOT_Y)
    val bend = atan2(-NEEDLE_X, NEEDLE_Y)
    return ((center - opening - bend) * 180f / PI.toFloat())
}

/** 放到 [progress]（0 到 1）时的角度，越放越靠里 */
internal fun vinylArmAngleAt(progress: Float): Float {
    val angle = vinylArmAngle(FIRST_GROOVE + (LAST_GROOVE - FIRST_GROOVE) * progress.coerceIn(0f, 1f))
    return (angle * STEPS_PER_DEGREE).roundToInt() / STEPS_PER_DEGREE
}

private val RestAngle = vinylArmAngle(FIRST_GROOVE) + REST_SWING

/** 电台和还没读出时长的歌停在第一圈 */
internal fun vinylProgress(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

private fun NowPlayingPlaybackSource.vinylArmAngles(): Flow<Float> =
    combine(playbackPositionFlow, playbackDurationFlow, ::vinylProgress).map(::vinylArmAngleAt).distinctUntilChanged()

/** 唱臂现在的位置。去看歌词再回来时还在原处 */
@Stable
internal class VinylArm {
    val angle = Animatable(RestAngle)

    /** 1 是抬着，0 是唱针落在唱片上 */
    val lift = Animatable(1f)

    /** 先摆到声槽上方，再放下，然后跟着进度往里走 */
    suspend fun play(angles: Flow<Float>) = angles.collectLatest { target ->
        angle.animateTo(target, NeriMotion.spring(SETTLE_DAMPING, SETTLE_STIFFNESS))
        lift.animateTo(0f, NeriMotion.smooth())
    }

    suspend fun rest() = coroutineScope {
        launch { lift.animateTo(1f, NeriMotion.snappy()) }
        launch { angle.animateTo(RestAngle, NeriMotion.spring(SETTLE_DAMPING, AWAY_STIFFNESS)) }
    }
}

/** 压在唱片上面的唱臂，不跟着唱片左右移动。[down] 为 false 时抬起来放回一边 */
@Composable
internal fun BoxScope.VinylTonearm(arm: VinylArm, down: Boolean, colors: VinylArmColors) {
    val source = LocalNowPlayingPlaybackSource.current
    LaunchedEffect(arm, down, source) { if (down) arm.play(source.vinylArmAngles()) else arm.rest() }
    VinylArmPicture(arm.angle::value, arm.lift::value, colors)
}

/** [angle] 是从正下方往里转了多少度，[lift] 是抬起了多少，都只在图层里读 */
@Composable
internal fun BoxScope.VinylArmPicture(angle: () -> Float, lift: () -> Float, colors: VinylArmColors) {
    val pivot = remember { TransformOrigin(PIVOT_X, PIVOT_Y) }
    Spacer(Modifier.matchParentSize().zIndex(ARM_LAYER).drawBehind { drawPivot(colors) })
    // 抬起来时影子离得远一些
    Spacer(
        Modifier.matchParentSize().zIndex(ARM_LAYER).graphicsLayer {
            val height = 0.35f + lift()
            transformOrigin = pivot
            rotationZ = angle()
            translationX = -size.width * 0.008f * height
            translationY = size.height * 0.013f * height
            alpha = 0.32f - 0.12f * lift()
            // 唱臂会伸到这一层外面，先画到另一张画布上会被裁掉
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }.drawWithCache {
            val shadow = armOutline(size.minDimension)
            onDrawBehind { drawPath(shadow, Color.Black) }
        }
    )
    Spacer(
        Modifier.matchParentSize().zIndex(ARM_LAYER).graphicsLayer {
            transformOrigin = pivot
            rotationZ = angle()
            scaleX = 1f + 0.012f * lift()
            scaleY = scaleX
        }.drawBehind { drawArm(colors) }
    )
}

internal class VinylArmColors(val metal: Color, val shine: Color, val shade: Color, val cartridge: Color, val base: Color, val edge: Color)

internal val VinylArmLight = VinylArmColors(
    metal = Color(0xFFD5D7DD), shine = Color(0xFFFFFFFF), shade = Color(0xFFA2A5AE),
    cartridge = Color(0xFF34353B), base = Color(0xFFF1F2F5), edge = Color(0x24000000)
)
internal val VinylArmDark = VinylArmColors(
    metal = Color(0xFFBDC0C8), shine = Color(0xFFF2F3F6), shade = Color(0xFF80838C),
    cartridge = Color(0xFF26272B), base = Color(0xFF3A3B41), edge = Color(0x3DFFFFFF)
)

private fun DrawScope.drawPivot(colors: VinylArmColors) {
    val side = size.minDimension
    val center = Offset(side * PIVOT_X, side * PIVOT_Y)
    val radius = side * 0.056f
    drawCircle(Color.Black.copy(alpha = 0.10f), radius * 1.06f, center.copy(y = center.y + side * 0.007f))
    drawCircle(colors.base, radius, center)
    drawCircle(colors.edge, radius, center, style = Stroke(side * 0.0022f))
}

/** 影子用的整个轮廓。几段合成一条路径，叠在一起的地方才不会更黑 */
private fun armOutline(side: Float): Path {
    val pivot = Offset(side * PIVOT_X, side * PIVOT_Y)
    val bend = pivot + Offset(0f, side * BEND_Y)
    val head = Path().apply {
        addRect(Rect(-side * 0.016f, 0f, side * 0.016f, side * (hypot(NEEDLE_X, NEEDLE_Y - BEND_Y))))
        transform(Matrix().apply { rotateZ(vinylHeadAngle()) })
    }
    return Path().apply {
        addRect(Rect(pivot.x - side * 0.022f, pivot.y - side * 0.083f, pivot.x + side * 0.022f, pivot.y - side * 0.033f))
        addRect(Rect(pivot.x - side * 0.0068f, pivot.y - side * 0.04f, pivot.x + side * 0.0068f, bend.y + side * 0.004f))
        addPath(head, bend)
    }
}

/** 唱臂朝正下方时的样子，转动交给图层 */
private fun DrawScope.drawArm(colors: VinylArmColors) {
    val side = size.minDimension
    val pivot = Offset(side * PIVOT_X, side * PIVOT_Y)
    val bend = pivot + Offset(0f, side * BEND_Y)
    val needle = pivot + Offset(side * NEEDLE_X, side * NEEDLE_Y)
    // 配重
    drawTube(colors, pivot.x, pivot.y - side * 0.083f, side * 0.044f, side * 0.05f)
    // 臂管
    drawLine(colors.metal, pivot - Offset(0f, side * 0.045f), bend, side * 0.0135f, StrokeCap.Round)
    val gleam = Offset(-side * 0.0026f, 0f)
    drawLine(colors.shine, pivot + gleam, bend + gleam, side * 0.0034f, StrokeCap.Round)
    // 唱头
    rotate(vinylHeadAngle(), bend) {
        val length = (needle - bend).getDistance()
        drawLine(colors.shade, bend + Offset(side * 0.004f, length * 0.62f), bend + Offset(side * 0.034f, length * 0.5f), side * 0.0045f, StrokeCap.Round)
        drawTube(colors, bend.x, bend.y - side * 0.004f, side * 0.032f, length * 0.92f)
        drawRoundRect(
            colors.cartridge, bend + Offset(-side * 0.0105f, length * 0.44f), Size(side * 0.021f, length * 0.4f), CornerRadius(side * 0.004f)
        )
    }
    // 转轴的盖子
    drawCircle(colors.shade, side * 0.0255f, pivot)
    drawCircle(colors.metal, side * 0.0235f, pivot)
    scale(0.4f, pivot) { drawCircle(colors.shine, side * 0.0235f, pivot) }
}

private fun vinylHeadAngle(): Float = atan2(-NEEDLE_X, NEEDLE_Y - BEND_Y) * 180f / PI.toFloat()

/** 竖着的一段圆柱，左边亮、右边暗 */
private fun DrawScope.drawTube(colors: VinylArmColors, centerX: Float, top: Float, width: Float, height: Float) {
    val left = centerX - width / 2f
    drawRoundRect(
        Brush.horizontalGradient(listOf(colors.metal, colors.shine, colors.metal, colors.shade), left, left + width),
        Offset(left, top), Size(width, height), CornerRadius(width * 0.24f)
    )
}
