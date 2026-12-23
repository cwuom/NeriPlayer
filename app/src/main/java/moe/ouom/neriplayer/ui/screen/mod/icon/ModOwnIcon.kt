package moe.ouom.neriplayer.ui.screen.mod.icon

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.authoring.icon.SvgIcon
import moe.ouom.neriplayer.mod.authoring.icon.SvgProblem
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconArt
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconImage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

/** 从图标网站拿一个图标回来：去哪里找、怎么复制、什么样的能用，一步一步说清楚 */
@Composable
internal fun ModOwnIcon(state: ModIconChooserState, onIcon: (SvgIcon) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val paste = rememberIconPaster(state, onIcon)
    val pick = rememberIconFilePicker(state, onIcon)
    var typing by remember { mutableStateOf(false) }
    ModNumberedSteps(listOf(CoreCommonR.string.mod_icon_step_find, CoreCommonR.string.mod_icon_step_copy, CoreCommonR.string.mod_icon_step_paste))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MiuixSettingsButton(paste, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(CoreCommonR.string.mod_icon_paste)) }
        MiuixSettingsOutlinedButton(pick, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(CoreCommonR.string.mod_icon_file)) }
    }
    AnimatedVisibility(state.problem != null) { ModIconProblem(state.problem ?: SvgProblem.NotAnIcon) }
    AnimatedVisibility(state.imported != null) { state.imported?.let { ModImportedIcon(it) } }
    if (typing) ModIconCode(state, onIcon)
    else MiuixSettingsTextButton({ typing = true }) { Text(stringResource(CoreCommonR.string.mod_icon_type)) }
    ModIconNote(stringResource(CoreCommonR.string.mod_icon_rules))
}

/** 自己写路径的人可以边改边看 */
@Composable
private fun ModIconCode(state: ModIconChooserState, onIcon: (SvgIcon) -> Unit) {
    var code by remember { mutableStateOf("M12 3L21 20H3Z") }
    MiuixSettingsTextField(code, { text ->
        code = text
        state.read(text)?.let(onIcon)
    }, label = { Text(stringResource(CoreCommonR.string.mod_icon_code)) }, minLines = 2, maxLines = 5)
}

@Composable
internal fun ModNumberedSteps(steps: List<Int>) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    steps.forEachIndexed { index, step -> ModNumberedStep(index + 1, stringResource(step)) }
}

@Composable
internal fun ModNumberedStep(number: Int, text: String, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(24.dp).clip(CircleShape).background(colors.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Text(number.toString(), style = MaterialTheme.typography.labelMedium, color = colors.primary)
    }
    Text(text, Modifier.weight(1f).padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ModIconProblem(problem: SvgProblem) {
    val colors = MaterialTheme.colorScheme
    Text(
        stringResource(
            when (problem) {
                SvgProblem.NotAnIcon -> CoreCommonR.string.mod_icon_problem_none
                SvgProblem.Unsupported -> CoreCommonR.string.mod_icon_problem_kind
                SvgProblem.TooDetailed -> CoreCommonR.string.mod_icon_problem_size
            }
        ),
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.errorContainer).padding(horizontal = 14.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodyMedium, color = colors.onErrorContainer
    )
}

/** 在浅色和深色上各画一遍，大小两种，一眼看出小的时候清不清楚 */
@Composable
private fun ModImportedIcon(icon: SvgIcon) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    val art = remember(icon) { ModIconArt(ModIconChoice(icon.shapes).icon()) }
    ModIconOn(art, Color(0xFFF4F4F7), Color(0xFF1C1C22), Modifier.weight(1f))
    ModIconOn(art, Color(0xFF1C1C22), Color(0xFFF4F4F7), Modifier.weight(1f))
}

@Composable
private fun ModIconOn(art: ModIconArt, background: Color, ink: Color, modifier: Modifier) = Surface(modifier, RoundedCornerShape(16.dp), background) {
    CompositionLocalProvider(LocalContentColor provides ink) {
        Row(
            Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ModIconImage(art, null, size = 44.dp)
            ModIconImage(art, null, size = 24.dp)
        }
    }
}
