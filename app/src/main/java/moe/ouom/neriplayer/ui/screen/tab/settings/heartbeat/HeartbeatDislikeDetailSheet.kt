package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog

/**
 * 单条条目的策略详情面板。
 *
 * 三档策略的互斥由 [DislikePolicyEdit.kt] 的纯函数保证，本组件只负责把
 * 勾选与滑杆动作转成那些函数的调用——这样「永久拉黑与抑制不能同勾」
 * 这类规则不会因为某个点击回调写漏而失效。
 *
 * 每次勾选立即写回 [onEntryChange]，不设「保存」按钮：用户点一下就走，
 * 不必再确认一次；写回失败由上层统一提示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HeartbeatDislikeDetailSheet(
    item: DislikeListItem,
    nowMs: Long,
    defaultSuppressCount: Int,
    onEntryChange: (DislikeEntry) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    // C1：sheet 内部持有当前条目。每次 apply 都用返回值刷新，
    // 连续编辑（先改次数再改日期）才不会基于打开时的旧对象互相覆盖。
    var currentEntry by remember(item.entry.key, item.entry.kind) {
        mutableStateOf(item.entry)
    }
    val entry = currentEntry
    var suppressEnabled by remember(entry.key) {
        mutableStateOf(entry.suppressCount != null)
    }
    var suppressValue by remember(entry.key) {
        mutableFloatStateOf(entry.currentSuppressForSlider(defaultSuppressCount).toFloat())
    }
    var dateEnabled by remember(entry.key) {
        mutableStateOf(remainingDays(entry, nowMs) != null)
    }
    var dateValue by remember(entry.key) {
        mutableFloatStateOf(
            entry.currentBlockDaysForSlider(
                nowMs = System.currentTimeMillis(),
                fallbackDays = DEFAULT_BLOCK_DAYS_FALLBACK,
            ).toFloat()
        )
    }
    var permanentEnabled by remember(entry.key) {
        mutableStateOf(entry.permanent)
    }

    fun applyAndRefresh(next: DislikeEntry) {
        currentEntry = next
        onEntryChange(next)
    }

    fun writeSuppress(enabled: Boolean) {
        suppressEnabled = enabled
        if (enabled) permanentEnabled = false
        applyAndRefresh(
            applySuppressPolicy(
                entry = entry,
                enabled = enabled,
                count = suppressValue.toInt(),
                nowMs = nowMs,
            )
        )
    }

    fun writeDate(enabled: Boolean, days: Int = dateValue.toInt()) {
        dateEnabled = enabled
        if (enabled) permanentEnabled = false
        applyAndRefresh(applyDatePolicy(entry, enabled, days, nowMs))
    }

    fun writePermanent(enabled: Boolean) {
        permanentEnabled = enabled
        if (enabled) {
            suppressEnabled = false
            dateEnabled = false
        }
        applyAndRefresh(applyPermanentPolicy(entry, enabled, nowMs))
    }

    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                if (item.subtitle.isNotEmpty()) {
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            // 弹窗高度有上限：三项策略加两条滑杆在窄屏上会超出，内容区自行滚动
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                PolicyToggleRow(
                    label = stringResource(R.string.heartbeat_dislike_policy_suppress),
                    valueText = stringResource(
                        R.string.heartbeat_dislike_policy_suppress_value,
                        suppressValue.toInt()
                    ),
                    checked = suppressEnabled,
                    onCheckedChange = ::writeSuppress,
                )
                if (suppressEnabled) {
                    PolicySlider(
                        label = stringResource(
                            R.string.heartbeat_dislike_policy_suppress_slider,
                            suppressValue.toInt()
                        ),
                        value = suppressValue,
                        valueRange = MIN_SUPPRESS_COUNT.toFloat()..MAX_SUPPRESS_COUNT.toFloat(),
                        steps = MAX_SUPPRESS_COUNT - MIN_SUPPRESS_COUNT - 1,
                        onValueChange = { suppressValue = it },
                        onValueChangeFinished = { writeSuppress(true) },
                    )
                }

                PolicyToggleRow(
                    label = stringResource(R.string.heartbeat_dislike_policy_date),
                    valueText = stringResource(
                        R.string.heartbeat_dislike_policy_date_value,
                        dateValue.toInt()
                    ),
                    checked = dateEnabled,
                    onCheckedChange = { writeDate(it) },
                )
                if (dateEnabled) {
                    PolicySlider(
                        label = stringResource(
                            R.string.heartbeat_dislike_policy_date_slider,
                            dateValue.toInt()
                        ),
                        value = dateValue,
                        valueRange = MIN_BLOCK_DAYS.toFloat()..MAX_BLOCK_DAYS.toFloat(),
                        steps = MAX_BLOCK_DAYS - MIN_BLOCK_DAYS - 1,
                        onValueChange = { dateValue = it },
                        onValueChangeFinished = { writeDate(true) },
                    )
                }

                PolicyToggleRow(
                    label = stringResource(R.string.heartbeat_dislike_policy_permanent),
                    valueText = "",
                    checked = permanentEnabled,
                    onCheckedChange = ::writePermanent,
                )

                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.heartbeat_dislike_policy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
                HorizontalDivider()

                TextButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.heartbeat_dislike_policy_remove),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.heartbeat_dislike_close))
            }
        },
    )
}

/** 一行策略开关：左侧勾选、中间标题、右侧当前值。 */
@Composable
private fun PolicyToggleRow(
    label: String,
    valueText: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (valueText.isNotEmpty()) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 滑杆行：标题一行、滑杆一行，左缩进与勾选框对齐。 */
@Composable
private fun PolicySlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = SLIDER_START_INSET, end = SLIDER_END_INSET)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps.coerceAtLeast(0),
            onValueChangeFinished = onValueChangeFinished,
        )
    }
}

// 文案已全部迁入 res/values*/strings_heartbeat_dislike.xml，此处只留布局常量

/** 日期拉黑滑杆的默认起始天数。 */
private const val DEFAULT_BLOCK_DAYS_FALLBACK = 3

private val SLIDER_START_INSET = 20.dp
private val SLIDER_END_INSET = 8.dp