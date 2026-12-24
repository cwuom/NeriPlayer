package moe.ouom.neriplayer.ui.screen.mod.reference

import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModHapticPlayer
import moe.ouom.neriplayer.mod.authoring.script.ApiEntry
import moe.ouom.neriplayer.mod.authoring.script.ScriptScanner
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.manual.ApiPart
import moe.ouom.neriplayer.mod.authoring.manual.ApiRole
import moe.ouom.neriplayer.mod.authoring.manual.ApiTopic
import moe.ouom.neriplayer.mod.haptic.HapticReader
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk
import moe.ouom.neriplayer.ui.screen.mod.ModTag
import moe.ouom.neriplayer.ui.screen.mod.create.CARD
import moe.ouom.neriplayer.ui.screen.mod.editor.ModCodeColors
import moe.ouom.neriplayer.ui.screen.mod.editor.rememberCodeColors
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely

@Composable
internal fun ModReferenceTopicCard(topic: ApiTopic, manual: ApiManual, state: ModReferenceState, use: ModReferenceUse) = Surface(
    Modifier.fillMaxWidth(), CARD, MaterialTheme.colorScheme.surfaceContainerLow
) {
    val open = state.isOpen(topic)
    val spoken = stringResource(if (open) CoreCommonR.string.mod_reference_expanded else CoreCommonR.string.mod_reference_collapsed)
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { state.toggle(topic) }.semantics { stateDescription = spoken }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    topic.title, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(topic.about, style = MaterialTheme.typography.bodyMedium)
                topic.entry.needs?.let { ModNeedsTag(it) }
            }
            ModExpandArrow(open)
        }
        AnimatedVisibility(open, enter = fadeIn() + expandVertically(NeriMotion.smooth()), exit = fadeOut() + shrinkVertically(NeriMotion.smooth())) {
            ModReferenceDetails(topic, manual, state, use)
        }
    }
}

/** 需要哪项权限。风险高的标出来，写之前就知道用户会多看一眼 */
@Composable
private fun ModNeedsTag(permission: String) =
    ModTag("@permission $permission", warning = ModPermission.find(permission)?.risk == ModPermissionRisk.High)

@Composable
private fun ModExpandArrow(open: Boolean) {
    val angle by animateFloatAsState(if (open) 180f else 0f, NeriMotion.smooth(), label = "mod-reference-arrow")
    Icon(Icons.Outlined.ExpandMore, contentDescription = null, Modifier.rotate(angle), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ModReferenceDetails(topic: ApiTopic, manual: ApiManual, state: ModReferenceState, use: ModReferenceUse) = Column(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
) {
    if (topic.more.isNotEmpty()) Text(topic.more, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val parts = remember(topic, manual) { manual.parts(topic) }
    val feel = if (topic.name == VIBRATE) rememberFeel() else null
    parts.forEachIndexed { index, part ->
        // 触感写得再细也不如摸一下
        if (feel != null && index == 0) return@forEachIndexed ModReferencePart(part, manual, CoreCommonR.string.mod_reference_feel) { { feel(it.name) } }
        // 从权限跳到用它的接口
        ModReferencePart(part, manual) { entry -> manual.find(entry.name)?.takeIf { part.role == ApiRole.NeededBy }?.let { { state.show(it) } } }
    }
    if (topic.code.isNotEmpty()) ModReferenceExample(topic, manual, use)
}

@Composable
private fun rememberFeel(): (String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember(context, scope) { ModHapticPlayer(context, scope) }
    return { player.play(HapticReader.read(JsonPrimitive(it))) }
}

@Composable
private fun ModReferencePart(part: ApiPart, manual: ApiManual, hint: Int? = null, target: (ApiEntry) -> (() -> Unit)?) = Column(
    verticalArrangement = Arrangement.spacedBy(6.dp)
) {
    Text(
        listOf(stringResource(roleTitle(part.role)), part.name, hint?.let { stringResource(it) }.orEmpty()).filter(String::isNotEmpty).joinToString("  "),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    // 只有名字没有说明的，例如加密方式，排成几行小标签
    if (part.entries.all { it.about(manual.chinese).isEmpty() }) ModReferenceWords(part.entries)
    else Column(Modifier.fillMaxWidth().clip(FIELDS).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f))) {
        part.entries.forEach { entry -> ModReferenceField(entry, manual, target(entry)) }
    }
}

private fun roleTitle(role: ApiRole): Int = when (role) {
    ApiRole.Takes -> CoreCommonR.string.mod_reference_takes
    ApiRole.Returns -> CoreCommonR.string.mod_reference_returns
    ApiRole.Contains -> CoreCommonR.string.mod_reference_contains
    ApiRole.Choices -> CoreCommonR.string.mod_reference_choices
    ApiRole.NeededBy -> CoreCommonR.string.mod_reference_needed_by
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModReferenceWords(entries: List<ApiEntry>) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
) { entries.forEach { ModTag(it.name) } }

/** 一个字段。它自己还有内容时可以继续点开，一层一层看到底 */
@Composable
private fun ModReferenceField(entry: ApiEntry, manual: ApiManual, target: (() -> Unit)?) {
    var open by remember(entry) { mutableStateOf(false) }
    val parts = remember(entry, manual) { if (target == null) manual.parts(entry) else emptyList() }
    val tap = target ?: if (parts.isEmpty()) null else ({ open = !open })
    Column(Modifier.fillMaxWidth().then(if (tap == null) Modifier else Modifier.clickable(onClick = tap)).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(entry.name + entry.call.orEmpty(), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                val about = entry.about(manual.chinese)
                if (about.isNotEmpty()) Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (target == null) entry.needs?.let { ModNeedsTag(it) }
            }
            if (parts.isNotEmpty()) ModExpandArrow(open)
        }
        AnimatedVisibility(open, enter = fadeIn() + expandVertically(NeriMotion.smooth()), exit = fadeOut() + shrinkVertically(NeriMotion.smooth())) {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                parts.forEach { ModReferencePart(it, manual) { null } }
            }
        }
    }
}

@Composable
private fun ModReferenceExample(topic: ApiTopic, manual: ApiManual, use: ModReferenceUse) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val context = LocalContext.current
    Text(stringResource(CoreCommonR.string.mod_reference_example), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ModCodeSample(topic.code)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        MiuixSettingsTextButton({
            context.getSystemService(ClipboardManager::class.java)?.copyPlainTextSafely("mod_example", topic.code)
        }) { Text(stringResource(CoreCommonR.string.mod_reference_copy)) }
        if (use.accepts(topic)) MiuixSettingsTextButton({ use.use(manual, topic) }) { Text(stringResource(use.label)) }
    }
}

/** 和编辑器里一样的配色。长的行左右滑着看，不折行 */
@Composable
internal fun ModCodeSample(code: String) {
    val colors = rememberCodeColors()
    val text = remember(code, colors) { highlight(code, colors) }
    Surface(Modifier.fillMaxWidth(), FIELDS, MaterialTheme.colorScheme.surfaceContainerHighest) {
        SelectionContainer {
            Text(
                text, Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), softWrap = false,
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace
            )
        }
    }
}

private fun highlight(code: String, colors: ModCodeColors): AnnotatedString = buildAnnotatedString {
    append(code)
    val tokens = ScriptScanner(code).scan()
    for (index in 0 until tokens.size) {
        val style = tokens.style(index)
        if (style.colored) addStyle(SpanStyle(Color(colors.styles[style.ordinal])), tokens.start(index), tokens.end(index))
    }
}

private const val VIBRATE = "neri.ui.vibrate"
private val FIELDS = RoundedCornerShape(12.dp)
