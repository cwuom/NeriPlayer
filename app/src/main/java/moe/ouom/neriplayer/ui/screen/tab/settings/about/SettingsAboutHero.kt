package moe.ouom.neriplayer.ui.screen.tab.settings.about

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.appicon.appIconShape
import moe.ouom.neriplayer.ui.component.appicon.drawAppIcon
import moe.ouom.neriplayer.ui.component.appicon.rememberAppIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.about.icon.AppIconSheet
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateChip

/** 关于页品牌区：系统同款自适应图标、应用名与构建标签，背后两团主题色光晕 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsAboutHero(installedAbis: String?) {
    var pickingIcon by rememberSaveable { mutableStateOf(false) }
    if (pickingIcon) AppIconSheet(onDismiss = { pickingIcon = false })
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
            AboutAppIcon(size = 96.dp, appName = appName, onClick = { pickingIcon = true })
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

/** 点图标可以换图标，右下角的小标记提示它能点 */
@Composable
private fun AboutAppIcon(size: Dp, appName: String, onClick: () -> Unit) {
    val icon = rememberAppIcon()
    val shape = appIconShape(size)
    val scheme = MaterialTheme.colorScheme
    val glowColor = scheme.primary
    Box {
        Box(
            modifier = Modifier
                .size(size)
                .shadow(elevation = 20.dp, shape = shape, ambientColor = glowColor, spotColor = glowColor)
                .clip(shape)
                .drawBehind { drawAppIcon(icon) }
                .clickable(onClickLabel = stringResource(R.string.app_icon_change), role = Role.Button, onClick = onClick)
                .semantics { contentDescription = appName }
        )
        Icon(
            imageVector = Icons.Outlined.Edit,
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 8.dp, y = 8.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest)
                .padding(7.dp)
        )
    }
}
