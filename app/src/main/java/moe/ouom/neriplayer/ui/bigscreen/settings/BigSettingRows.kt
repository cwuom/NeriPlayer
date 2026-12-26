package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ksp.annotations.AutoSettingEntry
import moe.ouom.neriplayer.ksp.annotations.AutoSettingSpec
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/**
 * 设置登记表里的一个开关
 *
 * 标题、说明和默认值都取自登记表，和手机设置页始终是同一份。
 * [save] 为空时直接写设置，要通知播放器的由调用方自己处理
 */
@Composable
internal fun BigSpecSwitch(
    setting: AutoSettingSpec<Boolean>, enabled: Boolean = true, @StringRes summaryRes: Int = setting.descriptionRes, save: (suspend (Boolean) -> Unit)? = null
) {
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val checked by remember(repository, setting) { repository.flow(setting) }.collectAsStateWithLifecycle(initialValue = setting.defaultValue)
    BigOptionRow(
        title = stringResource(setting.titleRes),
        summary = if (summaryRes == 0) null else stringResource(summaryRes),
        switched = checked,
        enabled = enabled,
        focusKey = setting.key,
        onClick = { scope.launch { if (save != null) save(!checked) else repository.set(setting, !checked) } }
    )
}

/** 设置登记表里的一个多选一，标题、说明和默认值取自登记表 */
@Composable
internal fun <T> BigSpecChoice(setting: AutoSettingSpec<T>, options: List<BigChoice<T>>, enabled: Boolean = true) {
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val current by remember(repository, setting) { repository.flow(setting) }.collectAsStateWithLifecycle(initialValue = setting.defaultValue)
    BigChoiceRow(
        title = stringResource(setting.titleRes),
        summary = if (setting.descriptionRes == 0) null else stringResource(setting.descriptionRes),
        options = options, current = current, focusKey = setting.key, enabled = enabled,
        onSelect = { scope.launch { repository.set(setting, it) } }
    )
}

/** 只登记了标题、读写另有方法的开关；[save] 里要通知播放器的一起做 */
@Composable
internal fun BigEntrySwitch(entry: AutoSettingEntry, flow: Flow<Boolean>, save: suspend (Boolean) -> Unit) {
    val scope = rememberStorageSafeScope()
    val checked by flow.collectAsStateWithLifecycle(initialValue = null)
    BigOptionRow(
        title = stringResource(entry.titleRes),
        summary = if (entry.descriptionRes == 0) null else stringResource(entry.descriptionRes),
        switched = checked == true,
        focusKey = "entry/${entry.titleRes}",
        onClick = { checked?.let { scope.launch { save(!it) } } }
    )
}

@Composable
internal fun BigSwitchRow(title: String, checked: Boolean, focusKey: String, summary: String? = null, onChange: (Boolean) -> Unit) =
    BigOptionRow(title = title, summary = summary, switched = checked, focusKey = focusKey, onClick = { onChange(!checked) })

@Immutable
internal class BigChoice<T>(val value: T, val label: String, val summary: String? = null)

/** 点开后从面板里选一个；[current] 不在选项里时按 [value] 显示 */
@Composable
internal fun <T> BigChoiceRow(
    title: String,
    options: List<BigChoice<T>>,
    current: T,
    focusKey: String,
    summary: String? = null,
    value: String? = options.firstOrNull { it.value == current }?.label,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    panels: BigPanelState = LocalBigScreen.current.panels,
    onSelect: (T) -> Unit
) {
    BigOptionRow(title = title, summary = summary, value = value, icon = icon, enabled = enabled, focusKey = focusKey, onClick = {
        panels.show(title) {
            BigChoiceList(options, current) {
                panels.close()
                onSelect(it)
            }
        }
    })
}

/** 面板里的单选列表，打开时焦点停在现在的选择上 */
@Composable
internal fun <T> BigChoiceList(options: List<BigChoice<T>>, selected: T, onSelect: (T) -> Unit) {
    val current = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (options.any { it.value == selected }) current.requestWhenLaidOut() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { option ->
            val checked = option.value == selected
            BigOptionRow(
                title = option.label,
                summary = option.summary,
                checked = checked,
                modifier = if (checked) Modifier.focusRequester(current) else Modifier,
                onClick = { onSelect(option.value) }
            )
        }
    }
}
