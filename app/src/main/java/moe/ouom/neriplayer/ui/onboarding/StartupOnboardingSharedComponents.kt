package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.haptic.HapticOutlinedButton
import moe.ouom.neriplayer.ui.theme.NeriDesign

@Composable
internal fun OnboardingActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    HapticOutlinedButton(
        onClick = onClick,
        modifier = modifier
            .widthIn(max = 104.dp)
            .defaultMinSize(minWidth = 1.dp, minHeight = 36.dp),
        shape = OnboardingControlShape,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun StatusPill(label: String, connected: Boolean) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = statusPillBackground(connected)
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = statusPillTextStyle(label.length),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            color = statusPillForeground(connected)
        )
    }
}

@Composable
private fun statusPillTextStyle(labelLength: Int): TextStyle {
    if (labelLength >= 14) return MaterialTheme.typography.labelSmall
    return standardStatusPillTextStyle(labelLength)
}

@Composable
private fun standardStatusPillTextStyle(labelLength: Int): TextStyle {
    return if (labelLength >= 10) MaterialTheme.typography.labelMedium
    else MaterialTheme.typography.labelLarge
}

/** 浅色 Material 的 surfaceContainerHigh 偏灰，铺在带主色光晕的背景上显脏，改用最浅的一档 */
internal fun usesBrightOnboardingCards(clean: Boolean, surface: Color): Boolean = !clean && surface.luminance() > 0.5f

@Composable
internal fun onboardingCardColor(): Color {
    val colors = MaterialTheme.colorScheme
    val bright = usesBrightOnboardingCards(NeriDesign.isClean, colors.surface)
    return if (bright) colors.surfaceContainerLowest else colors.surfaceContainerHigh
}

/** 可以点选的卡片没选中时的底色 */
@Composable
internal fun onboardingOptionColor(): Color {
    val colors = MaterialTheme.colorScheme
    val bright = usesBrightOnboardingCards(NeriDesign.isClean, colors.surface)
    return if (bright) colors.surfaceContainerLowest else colors.surfaceContainerLow
}

/**
 * Material 选中的卡片铺着 secondaryContainer，里面的字和图标要用配套的 onSecondaryContainer：
 * 系统对比度调高时这个底色会变深，换成别的颜色就看不清
 */
@Composable
internal fun startupSelectedInk(selected: Boolean, otherwise: Color): Color =
    if (selected && !NeriDesign.isClean) MaterialTheme.colorScheme.onSecondaryContainer else otherwise

@Composable
private fun statusPillBackground(connected: Boolean): Color {
    val colors = MaterialTheme.colorScheme
    return if (connected) colors.primary.copy(alpha = 0.14f)
    else colors.onSurfaceVariant.copy(alpha = 0.08f)
}

@Composable
private fun statusPillForeground(connected: Boolean): Color {
    val colors = MaterialTheme.colorScheme
    return if (connected) colors.primary else colors.onSurfaceVariant
}

@Composable
internal fun HintCard(body: String) {
    HintCardSurface { HintCardBody(body) }
}

@Composable
internal fun HintCard(title: String, body: String, content: @Composable ColumnScope.() -> Unit) {
    HintCardSurface {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        HintCardBody(body)
        content()
    }
}

@Composable
private fun HintCardBody(body: String) {
    Text(
        body,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun HintCardSurface(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    OnboardingGlassSurface(
        shape = OnboardingCardShape,
        color = onboardingCardColor()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}
