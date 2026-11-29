package moe.ouom.neriplayer.ui.screen.tab.settings.about

import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateChip
import moe.ouom.neriplayer.ui.theme.ContinuousRoundedCornerShape
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 关于页品牌区：系统同款自适应图标、应用名与构建标签，背后两团主题色光晕 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsAboutHero(installedAbis: String?) {
    val scheme = MaterialTheme.colorScheme
    val appName = stringResource(CoreCommonR.string.app_name)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            // 光晕必须在容器内完全淡出，否则列表边缘会切出一道硬边
            val radius = minOf(size.height * 0.36f, size.width * 0.34f)
            drawGlow(scheme.primary.copy(alpha = 0.22f), Offset(size.width * 0.42f, size.height * 0.38f), radius)
            drawGlow(scheme.tertiary.copy(alpha = 0.18f), Offset(size.width * 0.60f, size.height * 0.52f), radius)
        }
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AboutAppIcon(size = 96.dp, contentDescription = appName)
            Spacer(Modifier.height(20.dp))
            Text(
                text = appName,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                color = scheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.about_tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppUpdateChip(BuildConfig.VERSION_NAME, emphasized = true)
                AppUpdateChip(
                    stringResource(if (BuildConfig.DEBUG) R.string.about_build_debug else R.string.about_build_release)
                )
                installedAbis?.let { AppUpdateChip(it) }
            }
        }
    }
}

private fun DrawScope.drawGlow(color: Color, center: Offset, radius: Float) {
    drawCircle(
        brush = Brush.radialGradient(listOf(color, Color.Transparent), center = center, radius = radius),
        radius = radius,
        center = center
    )
}

@Composable
private fun AboutAppIcon(size: Dp, contentDescription: String) {
    val context = LocalContext.current
    val icon = remember(context) {
        (ContextCompat.getDrawable(context, R.mipmap.ic_launcher)?.mutate() as? AdaptiveIconDrawable)?.also {
            (it.foreground as? BitmapDrawable)?.apply {
                setMipMap(true)
                setFilterBitmap(true)
            }
        }
    }
    val shape = if (NeriDesign.isClean) ContinuousRoundedCornerShape(size * 0.28f) else RoundedCornerShape(size * 0.3f)
    val glowColor = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(size)
            .shadow(elevation = 20.dp, shape = shape, ambientColor = glowColor, spotColor = glowColor)
            .clip(shape)
            .clearAndSetSemantics { this.contentDescription = contentDescription }
            .drawBehind { drawAdaptiveIcon(icon) }
    )
}

/** 自适应图标两层都是 108dp，只有中间 72dp 可见，所以向外扩出四分之一 */
private fun DrawScope.drawAdaptiveIcon(icon: AdaptiveIconDrawable?) {
    if (icon == null) return
    val inset = (size.minDimension * 0.25f).roundToInt()
    drawIntoCanvas { canvas ->
        listOfNotNull(icon.background, icon.foreground).forEach { layer ->
            layer.setBounds(-inset, -inset, size.width.roundToInt() + inset, size.height.roundToInt() + inset)
            layer.draw(canvas.nativeCanvas)
        }
    }
}
