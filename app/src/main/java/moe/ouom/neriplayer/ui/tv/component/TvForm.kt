package moe.ouom.neriplayer.ui.tv.component

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.tv.phone.PhoneEntryField
import moe.ouom.neriplayer.ui.tv.phone.TvPhoneEntry

internal class TvFormField(
    val key: String,
    @param:StringRes val labelRes: Int,
    val initial: String = "",
    val type: KeyboardType = KeyboardType.Text,
    val hint: String = "",
    val required: Boolean = true
)

@Composable
internal fun rememberTvFormValues(fields: List<TvFormField>): SnapshotStateMap<String, String> =
    remember { mutableStateMapOf<String, String>().apply { fields.forEach { put(it.key, it.initial) } } }

/**
 * 面板里填的一张表
 *
 * 每一项平时是一行普通选项，按确定键才变成输入框，方向键不会困在输入框里。
 * 嫌遥控器打字慢，可以扫码在手机上填。
 * [message] 放在按钮上面，用来说明哪里没填对；表单会暂时换成别的内容时，[values] 要放在外面记着
 */
@Composable
internal fun TvForm(
    fields: List<TvFormField>,
    submitLabel: String,
    message: String?,
    busy: Boolean = false,
    values: SnapshotStateMap<String, String> = rememberTvFormValues(fields),
    intro: String? = null,
    onSubmit: (Map<String, String>) -> Unit
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var onPhone by remember { mutableStateOf(false) }
    val filled = { fields.all { !it.required || !values[it.key].isNullOrBlank() } }
    if (onPhone) return TvPhoneEntry(fields.map { it.onPhone(values[it.key].orEmpty()) }, onBack = { onPhone = false }) { entered ->
        onPhone = false
        // 手机上留空的不动，电视上原来填好的还在
        entered.forEach { (key, value) -> if (value.isNotBlank()) values[key] = value }
        if (filled()) onSubmit(values.toMap())
    }
    val ready = !busy && filled()
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (intro != null) Text(
            intro, style = TvText.body, color = LocalContentColor.current.copy(alpha = 0.8f), modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp)
        )
        TvOptionRow(
            title = stringResource(AppR.string.tv_phone_entry), summary = stringResource(AppR.string.tv_phone_entry_desc),
            icon = Icons.Rounded.QrCode2, enabled = !busy, onClick = { onPhone = true }
        )
        fields.forEach { field ->
            TvFormRow(field, values[field.key].orEmpty(), editing == field.key, onEdit = { editing = field.key }, onDone = {
                values[field.key] = it
                editing = null
            })
        }
        if (message != null) Text(
            message, style = TvText.label, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        TvButton(
            submitLabel, onClick = { if (ready) onSubmit(values.toMap()) }, icon = Icons.Rounded.Check, enabled = ready,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
        // 有的电视键盘浮在屏幕上，不会让出位置；下面垫高一些，正在填的那行才能滚到键盘上面
        if (editing != null) Spacer(Modifier.height(FloatingKeyboardRoom))
    }
}

private val FloatingKeyboardRoom = 300.dp

/** 电视上已经填好的，手机上可以留空 */
@Composable
internal fun TvFormField.onPhone(filled: String) =
    PhoneEntryField(key, stringResource(labelRes), hint, secret = type == KeyboardType.Password, required = required && filled.isBlank())

@Composable
private fun TvFormRow(field: TvFormField, value: String, editing: Boolean, onEdit: () -> Unit, onDone: (String) -> Unit) {
    val row = remember { FocusRequester() }
    var returning by remember { mutableStateOf(false) }
    LaunchedEffect(editing) {
        if (!editing && returning) row.requestWhenLaidOut()
        returning = editing
    }
    if (editing) return Column(Modifier.padding(horizontal = 4.dp)) {
        TvLine(stringResource(field.labelRes), TvText.label, Modifier.padding(start = 14.dp, bottom = 4.dp), alpha = 0.7f)
        TvTextInput(value, onDone, type = field.type)
    }
    val secret = field.type == KeyboardType.Password
    TvOptionRow(
        title = stringResource(field.labelRes),
        summary = value.ifEmpty { field.hint }.let { if (secret && value.isNotEmpty()) "•".repeat(value.length.coerceAtMost(12)) else it },
        onClick = onEdit,
        modifier = Modifier.focusRequester(row)
    )
}
