package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.materialkolor.blend.Blend
import com.materialkolor.hct.Hct
import com.materialkolor.palettes.TonalPalette
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import moe.ouom.neriplayer.ui.theme.NeriDesign

/**
 * 一种状态的配色。[accent] 画数字、进度、圆点；[container] / [onContainer] 画徽标和色块。
 */
@Immutable
internal data class DislikeStatusColors(val accent: Color, val container: Color, val onContainer: Color)

/**
 * 四种状态的配色，跟随界面风格。
 *
 * Material You：见 [materialStatusColors]。
 * Clean：固定的系统红、靛、橙；浅色主题用加深的色值，否则直接当文字在白底上对比度不到 3:1。
 */
@Composable
internal fun DislikeStatus.colors(): DislikeStatusColors {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    if (this == DislikeStatus.EXPIRED) {
        return if (NeriDesign.isClean) {
            DislikeStatusColors(scheme.outline, scheme.outline.copy(alpha = 0.15f), scheme.outline)
        } else {
            DislikeStatusColors(scheme.outline, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        }
    }
    if (!NeriDesign.isClean) {
        // 取动画终点的主色：换肤过渡期间不必逐帧重算色彩空间
        val primary = LocalNeriTargetColorScheme.current.primary
        return remember(this, primary, dark) { materialStatusColors(this, primary, dark) }
    }
    val tint = when (this) {
        DislikeStatus.PERMANENT -> if (dark) Color(0xFFFF6961) else Color(0xFFD70015)
        DislikeStatus.COUNT -> if (dark) Color(0xFF8E8CFF) else Color(0xFF4B48C9)
        else -> if (dark) Color(0xFFFFB340) else Color(0xFFB25000)
    }
    return DislikeStatusColors(tint, tint.copy(alpha = 0.15f), tint)
}

/**
 * Material You 的状态色：语义色相向当前主色调和，再按 M3 的色调阶取强调色和容器色。
 *
 * 不直接用 error / primary / tertiary：壁纸或封面偏暖时三者会落在同一片粉橙里，分布条分不出段。
 */
internal fun materialStatusColors(status: DislikeStatus, primary: Color, dark: Boolean): DislikeStatusColors {
    val semantic = Hct.from(status.semanticHue, STATUS_CHROMA, STATUS_KEY_TONE)
    val source = Hct.fromInt(primary.toArgb())
    // 黑白灰配色的色相没有意义，不参与调和
    val hue = if (source.chroma < MIN_HARMONIZE_CHROMA) semantic.hue else Blend.harmonize(semantic, source).hue
    val palette = TonalPalette.fromHueAndChroma(hue, STATUS_CHROMA)
    return DislikeStatusColors(
        accent = Color(palette.tone(if (dark) 80 else 40)),
        container = Color(palette.tone(if (dark) 30 else 90)),
        onContainer = Color(palette.tone(if (dark) 90 else 30)),
    )
}

/** 三个色相拉得足够开，各自调和（最多偏 15°）之后仍然分得清。 */
private val DislikeStatus.semanticHue: Double
    get() = when (this) {
        DislikeStatus.PERMANENT -> 12.0
        DislikeStatus.COUNT -> 280.0
        DislikeStatus.DATE -> 82.0
        DislikeStatus.EXPIRED -> error("已失效用中性色，没有语义色相")
    }

private const val STATUS_CHROMA = 44.0
private const val STATUS_KEY_TONE = 50.0
private const val MIN_HARMONIZE_CHROMA = 5.0

@Composable
internal fun DislikeStatus.tint(): Color = colors().accent

/** 不代表某个状态的强调色块（空状态插图等）。 */
@Composable
@ReadOnlyComposable
internal fun dislikeAccentColors(): DislikeStatusColors {
    val scheme = MaterialTheme.colorScheme
    return if (NeriDesign.isClean) {
        DislikeStatusColors(scheme.primary, scheme.primary.copy(alpha = 0.15f), scheme.primary)
    } else {
        DislikeStatusColors(scheme.primary, scheme.primaryContainer, scheme.onPrimaryContainer)
    }
}

/** 徽标、图例这类小胶囊的形状：Clean 用全圆角，Material 用 M3 的小圆角。 */
internal val dislikePillShape: Shape
    @Composable @ReadOnlyComposable get() = if (NeriDesign.isClean) CircleShape else RoundedCornerShape(8.dp)

internal fun DislikeStatus.icon(): ImageVector = when (this) {
    DislikeStatus.PERMANENT -> Icons.Rounded.Lock
    DislikeStatus.COUNT -> Icons.Rounded.SkipNext
    DislikeStatus.DATE -> Icons.Rounded.HourglassTop
    DislikeStatus.EXPIRED -> Icons.Rounded.Restore
}

@Composable
internal fun DislikeStatus.label(): String = stringResource(
    when (this) {
        DislikeStatus.PERMANENT -> R.string.heartbeat_dislike_status_permanent
        DislikeStatus.COUNT -> R.string.heartbeat_dislike_status_count
        DislikeStatus.DATE -> R.string.heartbeat_dislike_status_date
        DislikeStatus.EXPIRED -> R.string.heartbeat_dislike_status_expired
    },
)

/** 模板的一句话描述，概览卡的「新标记默认」和批量面板共用。 */
@Composable
internal fun DislikePolicyTemplate.summary(): String {
    val normalized = normalized()
    if (normalized.permanent) return stringResource(R.string.heartbeat_dislike_template_permanent)
    val parts = buildList {
        normalized.suppressCount?.let {
            add(pluralStringResource(R.plurals.heartbeat_dislike_template_count, it, it))
        }
        normalized.blockDays?.let {
            add(pluralStringResource(R.plurals.heartbeat_dislike_template_days, it, it))
        }
    }
    return parts.joinToString(stringResource(R.string.heartbeat_dislike_separator))
}

/** 模板对应的主状态，用来给描述配色。 */
internal fun DislikePolicyTemplate.primaryStatus(): DislikeStatus {
    val normalized = normalized()
    return when {
        normalized.permanent -> DislikeStatus.PERMANENT
        normalized.suppressCount != null -> DislikeStatus.COUNT
        else -> DislikeStatus.DATE
    }
}

/** 图例与概览条的固定顺序：从「最严格」到「已不生效」。 */
internal val DislikeStatusOrder = listOf(
    DislikeStatus.PERMANENT,
    DislikeStatus.COUNT,
    DislikeStatus.DATE,
    DislikeStatus.EXPIRED,
)
