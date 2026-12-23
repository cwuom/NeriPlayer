package moe.ouom.neriplayer.ui.onboarding

import android.content.res.Resources
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.locale.getDisplayName
import moe.ouom.neriplayer.ui.theme.ContinuousRoundedCornerShape
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private const val STARTUP_LANGUAGE_COLUMNS = 2

@Composable
internal fun StartupLanguageStepBody(
    selectedLanguage: LanguageManager.Language,
    onSelectLanguage: (LanguageManager.Language) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(AppR.string.onboarding_language_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
            Text(
                text = stringResource(AppR.string.onboarding_language_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant
            )
        }
        StartupSystemLanguageCard(
            selected = selectedLanguage == LanguageManager.Language.SYSTEM,
            onClick = { onSelectLanguage(LanguageManager.Language.SYSTEM) }
        )
        val languages = remember { startupLanguageOrder(systemLocales()) }
        languages.chunked(STARTUP_LANGUAGE_COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                row.forEach { language ->
                    StartupLanguageTile(
                        language = language,
                        selected = language == selectedLanguage,
                        onClick = { onSelectLanguage(language) },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
                if (row.size < STARTUP_LANGUAGE_COLUMNS) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** 手机里设置过的语言排在最前，其余按固定顺序 */
internal fun startupLanguageOrder(systemLocales: List<Locale>): List<LanguageManager.Language> =
    (systemLocales.mapNotNull(LanguageManager.Language::matching) + LanguageManager.Language.translated).distinct()

// 应用语言会改写默认 Locale, 系统语言要从系统资源取
private fun systemLocales(): List<Locale> {
    val locales = Resources.getSystem().configuration.locales
    return List(locales.size()) { locales[it] }
}

@Composable
private fun StartupSystemLanguageCard(selected: Boolean, onClick: () -> Unit) {
    val systemLocale = remember { systemLocales().firstOrNull() ?: Locale.ROOT }
    StartupLanguageSurface(selected, onClick, Modifier.fillMaxWidth()) {
        StartupSystemLanguageGlyph(selected)
        Column(modifier = Modifier.weight(1f)) {
            StartupLanguageName(LanguageManager.Language.SYSTEM.getDisplayName(LocalContext.current), selected)
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(
                    AppR.string.onboarding_language_system_current,
                    systemLocale.getDisplayName(systemLocale)
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = startupSelectedInk(selected, MaterialTheme.colorScheme.onSurfaceVariant)
            )
        }
        StartupLanguageCheck(selected)
    }
}

@Composable
private fun StartupLanguageTile(
    language: LanguageManager.Language,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    StartupLanguageSurface(selected, onClick, modifier) {
        StartupLanguageName(language.nativeName, selected, Modifier.weight(1f))
        StartupLanguageCheck(selected)
    }
}

@Composable
private fun StartupLanguageName(name: String, selected: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = name,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = startupSelectedInk(selected, colors.onSurface),
        modifier = modifier
    )
}

@Composable
private fun StartupLanguageCheck(selected: Boolean) {
    AnimatedVisibility(
        visible = selected,
        enter = fadeIn(tween(160)) + scaleIn(spring(0.5f, 500f), initialScale = 0.4f),
        exit = fadeOut(tween(120)) + scaleOut(tween(140), targetScale = 0.6f)
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = startupSelectedInk(selected = true, MaterialTheme.colorScheme.primary),
            modifier = Modifier.size(24.dp)
        )
    }
}

@Composable
private fun StartupLanguageSurface(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    // Material 选中后卡片圆角放大, 形状本身就是反馈
    val corner by animateDpAsState(
        targetValue = if (selected) 28.dp else 18.dp,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 420f),
        label = "startup_language_corner"
    )
    val shape = if (clean) ContinuousRoundedCornerShape(20.dp) else RoundedCornerShape(corner)
    val resting = onboardingOptionColor()
    val container by animateColorAsState(
        targetValue = when {
            clean -> colors.surfaceContainerHigh
            selected -> colors.secondaryContainer
            else -> resting
        },
        animationSpec = tween(260),
        label = "startup_language_container"
    )
    val borderColor by animateColorAsState(
        targetValue = if (clean && selected) colors.primary else colors.outlineVariant.copy(alpha = if (clean) 1f else 0f),
        animationSpec = tween(220),
        label = "startup_language_border"
    )
    Surface(
        modifier = modifier
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = container,
        border = BorderStroke(if (clean && selected) 1.5.dp else 0.5.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

@Composable
private fun StartupSystemLanguageGlyph(selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    val background by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.surfaceContainerHighest,
        animationSpec = tween(240),
        label = "startup_language_glyph"
    )
    val foreground = if (selected) colors.onPrimary else colors.onSurfaceVariant
    val shape = when {
        clean -> ContinuousRoundedCornerShape(14.dp)
        selected -> remember { StartupScallopShape(lobes = 8, depth = 0.14f) }
        else -> CircleShape
    }
    Box(
        modifier = Modifier
            .size(46.dp)
            .background(background, shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Translate,
            contentDescription = null,
            tint = foreground,
            modifier = Modifier.size(22.dp)
        )
    }
}
