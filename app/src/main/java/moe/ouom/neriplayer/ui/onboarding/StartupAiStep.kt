package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.control.Switch
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentStatusContent
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricAlignController
import moe.ouom.neriplayer.ui.component.lyrics.rememberWordAlignmentActions
import moe.ouom.neriplayer.ui.component.lyrics.wordAlignmentStatus
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.VocalSeparationModels

private const val WORD_SYNC_DEMO_MILLIS = 3_600

/** 在本机运行的两个模型：给歌词对上逐字时间，和把人声从歌里分出来。下载在后台进行，不用停在这一页等 */
@Composable
internal fun StartupAiStepBody() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StartupWordAlignmentCard()
        StartupVocalSeparationCard()
        Text(
            text = stringResource(AppR.string.onboarding_ai_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StartupWordAlignmentCard() {
    val controller by rememberLyricAlignController()
    val setup by produceState(LyricAlignSetup(), controller) { controller?.state?.collect { value = it } }
    StartupWordAlignmentCard(
        setup = setup,
        onEnabledChange = { controller?.setEnabled(it) },
        onAction = rememberWordAlignmentActions(controller, enableOnImport = true) {}
    )
}

@Composable
internal fun StartupWordAlignmentCard(
    setup: LyricAlignSetup,
    onEnabledChange: (Boolean) -> Unit,
    onAction: (WordAlignmentAction) -> Unit
) {
    OnboardingGlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column {
            Column(
                modifier = Modifier
                    .toggleable(setup.enabled, enabled = setup.supported, role = Role.Switch, onValueChange = onEnabledChange)
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    StartupAiIcon(Icons.Rounded.Subtitles, active = setup.enabled)
                    Text(
                        text = stringResource(CoreCommonR.string.settings_lyric_word_alignment),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Switch(checked = setup.enabled, onCheckedChange = null, enabled = setup.supported)
                }
                StartupWordSyncDemo(wordByWord = setup.enabled)
            }
            CompositionLocalProvider(
                LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant
            ) {
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                    WordAlignmentStatusContent(wordAlignmentStatus(setup), onAction)
                }
            }
        }
    }
}

/** 一句歌词：关着时整行一起亮，打开后跟着唱到的字一个个亮 */
@Composable
private fun StartupWordSyncDemo(wordByWord: Boolean) {
    val colors = MaterialTheme.colorScheme
    val waiting = colors.onSurface.copy(alpha = 0.32f)
    val sung = animateColorAsState(if (wordByWord) colors.primary else colors.onSurface, tween(320), label = "word_sync_color")
    val sweep = rememberInfiniteTransition(label = "word_sync").animateFloat(
        initialValue = -0.15f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(tween(WORD_SYNC_DEMO_MILLIS, easing = LinearEasing), RepeatMode.Restart),
        label = "word_sync_sweep"
    )
    Text(
        text = stringResource(AppR.string.onboarding_ai_demo_line),
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { }
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val brush = if (wordByWord) {
                    val edge = size.width * sweep.value
                    val soft = size.width * 0.06f
                    Brush.horizontalGradient(listOf(sung.value, waiting), startX = edge - soft, endX = edge + soft)
                } else {
                    SolidColor(sung.value)
                }
                drawRect(brush, blendMode = BlendMode.SrcIn)
            },
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun StartupVocalSeparationCard() {
    val controller = remember { Karaoke.controllerOrNull() }
    val ready = controller?.state?.collectAsStateWithLifecycle()?.value?.ready == true
    OnboardingGlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                StartupAiIcon(Icons.Rounded.Mic, active = ready)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(CoreCommonR.string.settings_card_ai_vocal_separation),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(AppR.string.onboarding_ai_vocal_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            VocalSeparationModels()
        }
    }
}

@Composable
private fun StartupAiIcon(icon: ImageVector, active: Boolean) {
    val colors = MaterialTheme.colorScheme
    val tile by animateColorAsState(if (active) colors.primary else colors.primaryContainer, tween(320), label = "ai_tile")
    Box(
        modifier = Modifier.size(44.dp).background(tile, OnboardingControlShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) colors.onPrimary else colors.onPrimaryContainer,
            modifier = Modifier.size(22.dp)
        )
    }
}

/** 完成页上还没下完的模型；进入应用后接着下 */
@Composable
internal fun StartupModelDownloads() {
    val alignment by rememberLyricAlignController()
    val words by produceState<KaraokeInstallState?>(null, alignment) { alignment?.state?.collect { value = it.install } }
    val karaoke = remember { Karaoke.controllerOrNull() }
    val vocals = karaoke?.state?.collectAsStateWithLifecycle()?.value?.install
    StartupModelDownloads(
        listOf(
            CoreCommonR.string.settings_card_ai_word_alignment to words,
            CoreCommonR.string.settings_card_ai_vocal_separation to vocals
        )
    )
}

@Composable
internal fun StartupModelDownloads(models: List<Pair<Int, KaraokeInstallState?>>) {
    val running = models.mapNotNull { (name, install) -> (install as? KaraokeInstallState.Downloading)?.let { name to it } }
    if (running.isEmpty()) return
    HintCard(
        title = stringResource(AppR.string.onboarding_ai_downloading_title),
        body = stringResource(AppR.string.onboarding_ai_downloading_desc)
    ) {
        running.forEach { (name, download) ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val bar = Modifier.weight(1f).height(6.dp).clip(CircleShape)
                if (download.totalBytes > 0L) {
                    LinearProgressIndicator(progress = { download.fraction }, modifier = bar)
                } else {
                    LinearProgressIndicator(modifier = bar)
                }
            }
        }
    }
}
