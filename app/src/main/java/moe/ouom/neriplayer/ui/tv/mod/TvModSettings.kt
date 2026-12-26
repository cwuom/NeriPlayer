package moe.ouom.neriplayer.ui.tv.mod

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
import moe.ouom.neriplayer.ui.screen.mod.modSliderText
import moe.ouom.neriplayer.ui.screen.mod.modSliderValue
import moe.ouom.neriplayer.ui.tv.component.TvFormField
import moe.ouom.neriplayer.ui.tv.component.TvFormRow
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.TvStepRow
import moe.ouom.neriplayer.ui.tv.component.TvSteps
import moe.ouom.neriplayer.ui.tv.settings.TvChoice
import moe.ouom.neriplayer.ui.tv.settings.TvChoiceList
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

/** 模组声明的设置项，换成遥控器好按的样子 */
@Composable
internal fun TvModSettings(mod: InstalledMod, vm: ModsViewModel, steps: TvSteps) {
    if (mod.manifest.settings.isEmpty()) return
    val values by vm.settings.collectAsStateWithLifecycle()
    TvModHeading(stringResource(CoreCommonR.string.mod_settings_title))
    mod.manifest.settings.forEach { setting ->
        TvModSetting(setting, values[setting.key] ?: setting.default, mod.running, steps, onPress = { AppContainer.mods.pressSetting(mod.id, setting.key) }) {
            vm.setSetting(mod.id, setting.key, it)
        }
    }
}

@Composable
internal fun TvModSetting(
    setting: ModSetting, value: JsonPrimitive?, running: Boolean, steps: TvSteps, onPress: () -> Unit, onChange: (JsonPrimitive) -> Unit
) = when (setting.type) {
    ModSettingType.Switch -> {
        val on = value?.booleanOrNull == true
        TvOptionRow(setting.title, summary = setting.description, switched = on, onClick = { onChange(JsonPrimitive(!on)) })
    }
    ModSettingType.Select -> TvModSelect(setting, value?.content, steps, onChange)
    ModSettingType.Slider -> TvModSlider(setting, value?.doubleOrNull ?: setting.min, onChange)
    ModSettingType.Text -> TvModText(setting, value?.content.orEmpty(), onChange)
    // 模组没在运行时点了没有人处理
    ModSettingType.Button -> TvOptionRow(setting.title, summary = setting.description, enabled = running, onClick = onPress)
}

@Composable
private fun TvModSelect(setting: ModSetting, selected: String?, steps: TvSteps, onChange: (JsonPrimitive) -> Unit) = TvOptionRow(
    setting.title, summary = setting.description, value = setting.options.firstOrNull { it.value == selected }?.title,
    modifier = steps.mark(setting.key), onClick = {
        steps.open(setting.key) {
            TvChoiceList(setting.options.map { TvChoice(it.value, it.title) }, selected.orEmpty()) {
                steps.back()
                onChange(JsonPrimitive(it))
            }
        }
    }
)

@Composable
private fun TvModSlider(setting: ModSetting, value: Double, onChange: (JsonPrimitive) -> Unit) {
    val step = remember(setting) { tvModSliderStep(setting) }
    fun move(by: Double) = onChange(JsonPrimitive(modSliderValue(setting, (value + by).coerceIn(setting.min, setting.max).toFloat())))
    TvStepRow(
        setting.title, modSliderText(setting, value.toFloat()), onLess = { move(-step) }, onMore = { move(step) }, summary = setting.description,
        canLess = value > setting.min, canMore = value < setting.max
    )
}

/** 按一下走多远：跟着模组写的步长走，格子太多时一次走好几格，不用按上百下 */
internal fun tvModSliderStep(setting: ModSetting): Double {
    val range = setting.max - setting.min
    if (setting.step <= 0.0) return range / SliderPresses
    return setting.step * ceil(range / setting.step / SliderPresses).coerceAtLeast(1.0)
}

private const val SliderPresses = 40

@Composable
private fun TvModText(setting: ModSetting, value: String, onChange: (JsonPrimitive) -> Unit) {
    var editing by remember(setting.key) { mutableStateOf(false) }
    val field = remember(setting) { TvFormField(setting.key, label = setting.title, hint = setting.description, required = false) }
    TvFormRow(field, value, editing, onEdit = { editing = true }, onDone = {
        editing = false
        if (it != value) onChange(JsonPrimitive(it))
    })
}

/** 往里走的那一步自己能滚动 */
@Composable
internal fun TvStepColumn(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
