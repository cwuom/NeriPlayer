package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.ceil
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigStepRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigSteps
import moe.ouom.neriplayer.ui.bigscreen.settings.BigChoice
import moe.ouom.neriplayer.ui.bigscreen.settings.BigChoiceList
import moe.ouom.neriplayer.ui.screen.mod.modSliderText
import moe.ouom.neriplayer.ui.screen.mod.modSliderValue
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

/** 模组声明的设置项，换成遥控器好按的样子 */
@Composable
internal fun BigModSettings(mod: InstalledMod, vm: ModsViewModel, steps: BigSteps) {
    if (mod.manifest.settings.isEmpty()) return
    val values by vm.settings.collectAsStateWithLifecycle()
    BigModHeading(stringResource(CoreCommonR.string.mod_settings_title))
    mod.manifest.settings.forEach { setting ->
        BigModSetting(setting, values[setting.key] ?: setting.default, mod.running, steps, onPress = { AppContainer.mods.pressSetting(mod.id, setting.key) }) {
            vm.setSetting(mod.id, setting.key, it)
        }
    }
}

@Composable
internal fun BigModSetting(
    setting: ModSetting, value: JsonPrimitive?, running: Boolean, steps: BigSteps, onPress: () -> Unit, onChange: (JsonPrimitive) -> Unit
) = when (setting.type) {
    ModSettingType.Switch -> {
        val on = value?.booleanOrNull == true
        BigOptionRow(setting.title, summary = setting.description, switched = on, onClick = { onChange(JsonPrimitive(!on)) })
    }
    ModSettingType.Select -> BigModSelect(setting, value?.content, steps, onChange)
    ModSettingType.Slider -> BigModSlider(setting, value?.doubleOrNull ?: setting.min, onChange)
    ModSettingType.Text -> BigModText(setting, value?.content.orEmpty(), onChange)
    // 模组没在运行时点了没有人处理
    ModSettingType.Button -> BigOptionRow(setting.title, summary = setting.description, enabled = running, onClick = onPress)
}

@Composable
private fun BigModSelect(setting: ModSetting, selected: String?, steps: BigSteps, onChange: (JsonPrimitive) -> Unit) = BigOptionRow(
    setting.title, summary = setting.description, value = setting.options.firstOrNull { it.value == selected }?.title,
    modifier = steps.mark(setting.key), onClick = {
        steps.open(setting.key) {
            BigChoiceList(setting.options.map { BigChoice(it.value, it.title) }, selected.orEmpty()) {
                steps.back()
                onChange(JsonPrimitive(it))
            }
        }
    }
)

@Composable
private fun BigModSlider(setting: ModSetting, value: Double, onChange: (JsonPrimitive) -> Unit) {
    val step = remember(setting) { bigModSliderStep(setting) }
    fun move(by: Double) = onChange(JsonPrimitive(modSliderValue(setting, (value + by).coerceIn(setting.min, setting.max).toFloat())))
    BigStepRow(
        setting.title, modSliderText(setting, value.toFloat()), onLess = { move(-step) }, onMore = { move(step) }, summary = setting.description,
        canLess = value > setting.min, canMore = value < setting.max
    )
}

/** 按一下走多远：跟着模组写的步长走，格子太多时一次走好几格，不用按上百下 */
internal fun bigModSliderStep(setting: ModSetting): Double {
    val range = setting.max - setting.min
    if (setting.step <= 0.0) return range / SliderPresses
    return setting.step * ceil(range / setting.step / SliderPresses).coerceAtLeast(1.0)
}

private const val SliderPresses = 40

@Composable
private fun BigModText(setting: ModSetting, value: String, onChange: (JsonPrimitive) -> Unit) {
    var editing by remember(setting.key) { mutableStateOf(false) }
    val field = remember(setting) { BigFormField(setting.key, label = setting.title, hint = setting.description, required = false) }
    BigFormRow(field, value, editing, onEdit = { editing = true }, onDone = {
        editing = false
        if (it != value) onChange(JsonPrimitive(it))
    })
}

/** 往里走的那一步自己能滚动 */
@Composable
internal fun BigStepColumn(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
