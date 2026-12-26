package moe.ouom.neriplayer.ui.bigscreen.mod

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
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
import moe.ouom.neriplayer.ui.bigscreen.component.keyScroll
import moe.ouom.neriplayer.ui.bigscreen.settings.BigChoice
import moe.ouom.neriplayer.ui.bigscreen.settings.BigChoiceList
import moe.ouom.neriplayer.ui.screen.mod.modSliderText
import moe.ouom.neriplayer.ui.screen.mod.modSliderValue
import moe.ouom.neriplayer.ui.screen.mod.sliderValue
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
    ModSettingType.Slider -> BigModSlider(setting, setting.sliderValue(value), onChange)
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
    val pace = remember(setting) { BigSliderPace(setting) }
    fun move(way: Int) = onChange(JsonPrimitive(modSliderValue(setting, (value + way * pace.stride(way)).coerceIn(setting.min, setting.max).toFloat())))
    BigStepRow(
        setting.title, modSliderText(setting, value.toFloat()), onLess = { move(-1) }, onMore = { move(1) }, summary = setting.description,
        canLess = value > setting.min, canMore = value < setting.max
    )
}

/**
 * 按一下走多远
 *
 * 平时一次一格，模组允许的每个值都选得到；朝同一边连着按，就开始大步走，格子再多也不用按上百下
 */
internal class BigSliderPace(setting: ModSetting, private val now: () -> Long = SystemClock::uptimeMillis) {
    private val range = setting.max - setting.min
    private val small = if (setting.step > 0.0) setting.step else range / FinePresses
    private val large = small * ceil(range / small / QuickPresses).coerceAtLeast(1.0)
    private var way = 0
    private var run = 0
    private var at = 0L

    fun stride(way: Int): Double {
        val time = now()
        run = if (way == this.way && time - at <= RunMillis) run + 1 else 1
        this.way = way
        at = time
        return if (run > StepsBeforeRun) large else small
    }
}

private const val FinePresses = 100
private const val QuickPresses = 25
private const val StepsBeforeRun = 4
private const val RunMillis = 500L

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
    Column(Modifier.keyScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
