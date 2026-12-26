package moe.ouom.neriplayer.ui.bigscreen.welcome

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.settings.BigLanguageList
import moe.ouom.neriplayer.ui.bigscreen.settings.bigLanguageName
import moe.ouom.neriplayer.ui.component.focus.keyScrollPastEnds
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.onboarding.StartupConsent
import moe.ouom.neriplayer.ui.onboarding.StartupPolicySections
import moe.ouom.neriplayer.ui.onboarding.StartupPrivacyPrinciples
import moe.ouom.neriplayer.ui.onboarding.rememberStartupConsent
import moe.ouom.neriplayer.ui.onboarding.startupPrivacyAgreeLabel
import moe.ouom.neriplayer.ui.theme.NeriTheme

private val TwoColumnWidth = 760.dp
private val ActionsWidth = 330.dp

/**
 * 电视和车机上的第一屏：选语言、看完使用说明，同意就进首页
 *
 * 手机引导里的外观、小组件、权限这些在这里用不到，登录和扫描放在设置里。
 * [canvas] 是电视或车机自己的画布，大小和底色由它定
 */
@Composable
internal fun BigWelcomePage(
    accepted: Boolean,
    onAccept: () -> Unit,
    onLanguageChanged: (LanguageManager.Language) -> Unit,
    canvas: @Composable (content: @Composable () -> Unit) -> Unit
) {
    val consent = rememberStartupConsent(accepted, onAccept, reading = true)
    val panels = remember { BigPanelState() }
    var leaving by rememberSaveable { mutableStateOf(accepted) }
    val finish = rememberBigWelcomeFinish(onFailed = { leaving = false })
    LaunchedEffect(accepted, leaving) {
        if (!accepted || !leaving) return@LaunchedEffect
        // 不取走的话一直算在等，保存失败以后按钮就按不动了
        consent.takeAnswer()
        finish()
    }
    NeriTheme(followSystemDark = false, forceDark = true, dynamicColor = false, seedColorHex = ThemeDefaults.DEFAULT_SEED_COLOR_HEX) {
        canvas {
            BigPanelHost(panels, Modifier.fillMaxSize()) {
                BigWelcomeLayout(
                    actions = { modifier ->
                        BigWelcomeActions(consent, panels, onLanguageChanged, modifier) {
                            leaving = true
                            if (!accepted) consent.agree()
                        }
                    },
                    summary = { BigPrivacySummary(it) }
                )
            }
        }
    }
}

/** 宽屏左右排；4:3 和竖屏放不下两栏，改成上下排。字长的语言一屏放不下时，方向键走到头会接着翻页 */
@Composable
private fun BigWelcomeLayout(actions: @Composable (Modifier) -> Unit, summary: @Composable (Modifier) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val page = rememberScrollState()
    val scrolling = Modifier.keyScrollPastEnds(page).verticalScroll(page).heightIn(min = maxHeight)
    if (maxWidth >= TwoColumnWidth) {
        Row(
            modifier = scrolling.fillMaxWidth().padding(horizontal = maxWidth * 0.06f, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(40.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            actions(Modifier.width(ActionsWidth))
            summary(Modifier.weight(1f))
        }
    } else {
        Column(
            modifier = scrolling.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically)
        ) {
            actions(Modifier.fillMaxWidth())
            summary(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun rememberBigWelcomeFinish(onFailed: () -> Unit): suspend () -> Unit {
    val repo = AppContainer.settingsRepo
    val failed by rememberUpdatedState(onFailed)
    return remember(repo) {
        {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    if (Locale.getDefault().language != Locale.CHINESE.language) repo.hideLyricTranslationUnlessChosen()
                    repo.setStartupOnboardingCompleted(true)
                }
            }
            saved.exceptionOrNull()?.let {
                NPLogger.e("Welcome", "Save onboarding completion failed", it)
                failed()
            }
        }
    }
}

@Composable
private fun BigWelcomeActions(
    consent: StartupConsent,
    panels: BigPanelState,
    onLanguageChanged: (LanguageManager.Language) -> Unit,
    modifier: Modifier,
    onAgree: () -> Unit
) {
    val context = LocalContext.current
    val language = LanguageManager.getCurrentLanguage(context)
    val languageTitle = stringResource(AppR.string.onboarding_finish_language)
    val policyTitle = stringResource(AppR.string.disclaimer_title)
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestWhenLaidOut(frames = 30) }
    Column(modifier) {
        Text("NeriPlayer", style = BigText.page.copy(fontSize = 40.sp, lineHeight = 48.sp), color = MaterialTheme.colorScheme.onSurface)
        Text(
            stringResource(AppR.string.about_tagline), style = BigText.section,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 32.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BigOptionRow(
                languageTitle, value = bigLanguageName(language), icon = Icons.Rounded.Language, modifier = Modifier.focusRequester(first),
                onClick = {
                    panels.show(languageTitle) {
                        BigLanguageList(language) {
                            panels.close()
                            LanguageManager.setLanguage(context, it)
                            onLanguageChanged(it)
                        }
                    }
                }
            )
            BigOptionRow(
                stringResource(AppR.string.disclaimer_show_details), icon = Icons.Rounded.Description,
                onClick = { panels.show(policyTitle) { BigPrivacyPolicy() } }
            )
        }
        Spacer(Modifier.height(24.dp))
        BigButton(
            text = startupPrivacyAgreeLabel(consent.accepted, consent.countdown),
            // 倒计时没走完也能停在这里，不然焦点会被赶到别处
            onClick = { if (consent.canAgree) onAgree() },
            icon = Icons.Rounded.Check,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun BigPrivacySummary(modifier: Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    StartupPrivacyPrinciples.forEach { principle ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), BigMetrics.cardShape)
                .padding(horizontal = 18.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(principle.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Column {
                Text(stringResource(principle.titleRes), style = BigText.title, color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(principle.bodyRes), style = BigText.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 一段一段地停，方向键就能把全文翻完 */
@Composable
private fun BigPrivacyPolicy() = Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    StartupPolicySections.forEach { section ->
        BigSurface(onClick = {}, shape = BigMetrics.rowShape, colors = BigSurfaceDefaults.card(), focusedScale = 1f, contentAlignment = Alignment.CenterStart) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(section.titleRes), style = BigText.title)
                section.lineRes.forEach { Text(stringResource(it), style = BigText.label, color = LocalContentColor.current.copy(alpha = 0.8f)) }
            }
        }
    }
}
