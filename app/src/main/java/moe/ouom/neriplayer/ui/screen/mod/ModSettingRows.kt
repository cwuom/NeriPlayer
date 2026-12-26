package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

/**
 * 模组声明设置项，控件由应用来画，外观和手感与其他设置一致
 *
 * [live] 用在弹窗的表单里：每敲一个字都交出去，点确认时才拿得到最后几个字。[running] 为 false 时
 * 模组没有在运行，设置照样能改，打开以后生效，按钮点了却没有人处理
 */
@Composable
internal fun ModSettingRows(
    settings: List<ModSetting>, values: Map<String, JsonPrimitive>, live: Boolean = false, running: Boolean = true,
    onPress: (String) -> Unit = {}, onChange: (String, JsonPrimitive) -> Unit
) {
    val focus = LocalFocusManager.current
    settings.forEach { setting ->
        val value = values[setting.key] ?: setting.default
        val change: (JsonPrimitive) -> Unit = { onChange(setting.key, it) }
        when (setting.type) {
            ModSettingType.Switch -> ModSwitchRow(setting.title, setting.description, value?.booleanOrNull == true) {
                change(JsonPrimitive(it))
            }
            ModSettingType.Select -> ModSelectSetting(setting, value?.content, change)
            ModSettingType.Slider -> ModSliderSetting(setting, setting.sliderValue(value), change)
            ModSettingType.Text -> ModTextSetting(setting, value?.content.orEmpty(), live, change)
            ModSettingType.Button -> ModRow(
                setting.title, Modifier.alpha(if (running) 1f else DISABLED_ALPHA), setting.description,
                leading = { ModIconTile(Icons.Outlined.TouchApp) }, enabled = running,
                onClick = {
                    // 文本框离开时才保存，按钮要用到刚填的内容，先让它存好
                    focus.clearFocus()
                    onPress(setting.key)
                }
            ) { ModChevron() }
        }
    }
}

@Composable
private fun ModSettingHeader(setting: ModSetting, value: String = "") {
    Text(
        listOf(setting.title, value).filter(String::isNotEmpty).joinToString("  "),
        style = MaterialTheme.typography.bodyLarge
    )
    if (setting.description.isNotBlank()) Text(
        setting.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ModSelectSetting(setting: ModSetting, selected: String?, onChange: (JsonPrimitive) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { ModSettingHeader(setting) }
    // 选项多的时候一行放几个，不必滚动半天才能看到下一项设置
    if (setting.options.size > MAX_CHOICE_ROWS) FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        setting.options.forEach { option ->
            ModChoiceChip(option.title, option.value == selected) { onChange(JsonPrimitive(option.value)) }
        }
    } else setting.options.forEach { option ->
        MiuixSettingsChoiceRow(option.title, option.value == selected, { onChange(JsonPrimitive(option.value)) })
    }
}

@Composable
private fun ModChoiceChip(title: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (selected) colors.primary else colors.onSurface.copy(alpha = 0.07f), label = "choice")
    Box(
        Modifier.clip(CircleShape).background(background).selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 40.dp).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) { Text(title, style = MaterialTheme.typography.labelLarge, color = if (selected) colors.onPrimary else colors.onSurface) }
}

/** 拖动时只更新显示，松手才保存并通知模组 */
@Composable
private fun ModSliderSetting(setting: ModSetting, value: Double, onChange: (JsonPrimitive) -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        var draft by remember(value) { mutableFloatStateOf(value.toFloat()) }
        ModSettingHeader(setting, modSliderText(setting, draft))
        MiuixSettingsSlider(
            value = draft.coerceIn(setting.min.toFloat(), setting.max.toFloat()),
            onValueChange = { draft = it },
            valueRange = setting.min.toFloat()..setting.max.toFloat(),
            steps = modSliderSteps(setting),
            showTicks = false,
            onValueChangeFinished = { onChange(JsonPrimitive(modSliderValue(setting, draft))) }
        )
    }

/** 更新以后设置可能换了类型，存着的旧值不一定是个能用的数 */
internal fun ModSetting.sliderValue(value: JsonPrimitive?): Double =
    (value?.doubleOrNull?.takeIf(Double::isFinite) ?: min).coerceIn(min, max)

internal fun modSliderSteps(setting: ModSetting): Int =
    if (setting.step <= 0.0) 0 else (((setting.max - setting.min) / setting.step).roundToInt() - 1).coerceIn(0, MAX_STEPS)

/** 小数位跟着步长走；没有步长时按范围的大小定，范围再窄也能分出一万份 */
private fun modSliderDigits(setting: ModSetting): Int =
    if (setting.step > 0.0) maxOf(BigDecimal.valueOf(setting.step).scale(), BigDecimal.valueOf(setting.min).scale(), 0)
    else (SLIDER_DIGITS - floor(log10(setting.max - setting.min)).toInt()).coerceAtLeast(0)

/** 按步长取整，避免把 0.30000001 这样的数交给模组 */
internal fun modSliderValue(setting: ModSetting, value: Float): Double {
    val stepped = if (setting.step <= 0.0) value.toDouble()
    else setting.min + ((value - setting.min) / setting.step).roundToInt() * setting.step
    return BigDecimal(stepped).setScale(modSliderDigits(setting), RoundingMode.HALF_UP).toDouble().coerceIn(setting.min, setting.max)
}

internal fun modSliderText(setting: ModSetting, value: Float): String =
    BigDecimal(modSliderValue(setting, value).toString()).stripTrailingZeros().toPlainString()

@Composable
private fun ModTextSetting(setting: ModSetting, value: String, live: Boolean, onChange: (JsonPrimitive) -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        var draft by remember(value) { mutableStateOf(value) }
        ModSettingHeader(setting)
        MiuixSettingsTextField(
            value = draft,
            onValueChange = {
                draft = it.take(MAX_TEXT_CHARS)
                if (live) onChange(JsonPrimitive(draft))
            },
            singleLine = true,
            // 离开输入框才保存，不必每敲一个字就叫醒模组
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).onFocusChanged {
                if (!live && !it.isFocused && draft != value) onChange(JsonPrimitive(draft))
            }
        )
    }

private const val DISABLED_ALPHA = 0.38f
private const val MAX_CHOICE_ROWS = 4
private const val MAX_STEPS = 200
private const val SLIDER_DIGITS = 4
private const val MAX_TEXT_CHARS = 2000
