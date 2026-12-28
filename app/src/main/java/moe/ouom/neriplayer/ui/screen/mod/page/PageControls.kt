package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ModPageOption
import moe.ouom.neriplayer.mod.page.PageInputKind
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.SliderBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TabsBlock
import moe.ouom.neriplayer.ui.component.common.NeriSearchField
import moe.ouom.neriplayer.ui.component.common.NeriSegmentedTabs
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.modSliderSteps
import moe.ouom.neriplayer.ui.screen.mod.modSliderText
import moe.ouom.neriplayer.ui.screen.mod.modSliderValue
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreTagChip
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground

private val RowPadding = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)

internal fun Modifier.dimmedUnless(enabled: Boolean): Modifier = if (enabled) this else alpha(0.5f)

@Composable
internal fun PageIconTile(icon: ModIcon?, warning: Boolean = false) {
    rememberModIcon(icon)?.let { ModIconTile(it, warning = warning) }
}

@Composable
internal fun PageSwitch(block: SwitchBlock, scene: PageScene) {
    val change: (Boolean) -> Unit = { scene.page.change(block.key, JsonPrimitive(it)) }
    ModRow(
        block.title, Modifier.dimmedUnless(block.enabled).toggleable(block.isOn, block.enabled, Role.Switch, onValueChange = change), block.detail,
        leading = { PageIconTile(block.icon) }
    ) { MiuixSettingsSwitch(checked = block.isOn, onCheckedChange = null, enabled = block.enabled) }
}

/** 选项收在菜单里，页面上只占一行 */
@Composable
internal fun PageSelect(block: SelectBlock, scene: PageScene) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.dimmedUnless(block.enabled)) {
        ModRow(
            block.title, description = block.detail, leading = { PageIconTile(block.icon) }, onClick = if (block.enabled) ({ open = true }) else null
        ) {
            Text(
                block.options.firstOrNull { it.value == block.value }?.title.orEmpty(), Modifier.widthIn(max = 160.dp), color = colors.primary,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Icon(Icons.Outlined.UnfoldMore, contentDescription = null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp)) {
            DropdownMenu(open, onDismissRequest = { open = false }) {
                block.options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.title) },
                        trailingIcon = if (option.value == block.value) ({ Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.primary) }) else null,
                        onClick = {
                            open = false
                            scene.page.change(block.key, option.value)
                        }
                    )
                }
            }
        }
    }
}

/** 拖动时只更新显示，松手才告诉脚本 */
@Composable
internal fun PageSlider(block: SliderBlock, scene: PageScene) = Column(RowPadding.dimmedUnless(block.enabled)) {
    val setting = remember(block) {
        ModSetting(block.key, ModSettingType.Slider, block.title, min = block.min.precise(), max = block.max.precise(), step = block.step.precise())
    }
    var draft by remember(block.position) { mutableFloatStateOf(block.position) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(block.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(
            modSliderText(setting, draft) + block.unit, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary
        )
    }
    if (block.detail.isNotEmpty()) PageDetail(block.detail)
    MiuixSettingsSlider(
        value = draft.coerceIn(block.min, block.max),
        onValueChange = { draft = it },
        enabled = block.enabled,
        valueRange = block.min..block.max,
        steps = modSliderSteps(setting),
        showTicks = false,
        onValueChangeFinished = { scene.page.change(block.key, JsonPrimitive(modSliderValue(setting, draft))) }
    )
}

/** 0.1f 直接变成双精度是 0.10000000149，按写出来的样子换算 */
private fun Float.precise(): Double = toString().toDouble()

@Composable
internal fun PageDetail(text: String) = Text(
    text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
)

/** 四个以内的短标签平分一行，再多就能左右滑 */
@Composable
internal fun PageTabs(block: TabsBlock, scene: PageScene) =
    PageTabRow(block.options, block.options.indexOfFirst { it.value == block.shown }) { scene.page.change(block.key, block.options[it].value) }

@Composable
internal fun PageTabRow(options: List<ModPageOption>, selected: Int, select: (Int) -> Unit) {
    MiniPlayerRevealOnPageChange { selected }
    if (options.size <= MAX_SEGMENTS && options.sumOf { it.title.length } <= MAX_SEGMENT_CHARS) {
        NeriSegmentedTabs(options.map { it.title }, selected, select, Modifier.fillMaxWidth().padding(horizontal = LocalPageInset.current))
        return
    }
    val translucent = LocalHasCustomBackground.current
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = LocalPageInset.current),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEachIndexed { index, option ->
            ExploreTagChip(
                option.title, index == selected, { select(index) }, selectedAlpha = if (translucent) 0.86f else 1f,
                unselectedAlpha = if (translucent) 0.74f else 1f, borderAlpha = if (translucent) 0.58f else 1f
            )
        }
    }
}

/** 正在输入的文字。脚本给了别的内容才换掉，只是把输入的原样送回来时不动光标 */
@Composable
private fun rememberTyping(block: InputBlock, scene: PageScene): Typing {
    val typing = rememberSaveable(block.key, saver = Typing.Saver) { Typing(block.value.orEmpty()) }
    LaunchedEffect(block.value) {
        // 界面上的值可能慢一步，以这一刻真正记着的为准
        val now = scene.page.textOf(block.key)
        if (block.value != null && now != typing.text) typing.text = now
    }
    return typing
}

private class Typing(text: String) {
    var text by mutableStateOf(text)

    companion object {
        val Saver = Saver<Typing, String>({ it.text }, ::Typing)
    }
}

@Composable
internal fun PageSearch(block: InputBlock, scene: PageScene) {
    val typing = rememberTyping(block, scene)
    NeriSearchField(
        typing.text,
        {
            typing.text = it
            scene.page.type(block.key, it)
        },
        block.placeholder.ifEmpty { block.title }, Modifier.fillMaxWidth().padding(horizontal = LocalPageInset.current),
        onSearch = { scene.page.submit(block.key, typing.text) }
    )
}

@Composable
internal fun PageInput(block: InputBlock, scene: PageScene) = Column(RowPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val typing = rememberTyping(block, scene)
    val multiline = block.kind == PageInputKind.Multiline
    if (block.title.isNotEmpty()) Text(block.title, style = MaterialTheme.typography.bodyLarge)
    MiuixSettingsTextField(
        typing.text,
        {
            typing.text = it.take(MAX_INPUT_CHARS)
            scene.page.type(block.key, typing.text)
        },
        Modifier.fillMaxWidth().heightIn(max = 260.dp), singleLine = !multiline, minLines = if (multiline) 3 else 1,
        placeholder = if (block.placeholder.isEmpty()) null else ({ Text(block.placeholder) }),
        keyboardOptions = inputKeyboard(block), keyboardActions = KeyboardActions { scene.page.submit(block.key, typing.text) },
        visualTransformation = if (block.kind == PageInputKind.Password) PasswordVisualTransformation() else VisualTransformation.None
    )
    // 模组改得了应用里的文字，这一句不能让它改
    if (block.kind == PageInputKind.Password) OriginalAppText {
        PageDetail(stringResource(CoreCommonR.string.mod_page_password_note, scene.page.owner))
    }
}

private fun inputKeyboard(block: InputBlock) = KeyboardOptions(
    keyboardType = when (block.kind) {
        PageInputKind.Number -> KeyboardType.Decimal
        PageInputKind.Password -> KeyboardType.Password
        else -> KeyboardType.Text
    },
    imeAction = if (block.kind == PageInputKind.Multiline) ImeAction.Default else ImeAction.Done
)

private const val MAX_SEGMENTS = 4
private const val MAX_SEGMENT_CHARS = 28
private const val MAX_INPUT_CHARS = 10_000
