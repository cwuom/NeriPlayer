package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import moe.ouom.neriplayer.ui.bigscreen.phone.BigPhoneEntry
import moe.ouom.neriplayer.ui.bigscreen.phone.PhoneEntryField
import moe.ouom.neriplayer.ui.bigscreen.phone.MAX_FILE_BYTES
import moe.ouom.neriplayer.ui.bigscreen.phone.PhoneEntryFile
import moe.ouom.neriplayer.ui.bigscreen.phone.PhoneEntryForm
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut

/** [labelRes] 是应用自己的字；模组给出的字没有编号，直接写在 [label] 里 */
internal class BigFormField(
    val key: String,
    @param:StringRes val labelRes: Int = 0,
    val initial: String = "",
    val type: KeyboardType = KeyboardType.Text,
    val hint: String = "",
    val required: Boolean = true,
    val label: String = ""
)

@Composable
private fun BigFormField.text(): String = if (labelRes == 0) label else stringResource(labelRes)

/** 这张表也可以换成从手机发一个文件来，收到后交给 [onPicked]。[others] 是排在前面的别的办法。选了个空文件时，手机上的网页会说 [empty] */
internal class BigFormFile(
    @param:StringRes val labelRes: Int, val empty: String, val others: @Composable () -> Unit = {}, val onPicked: (ByteArray) -> Unit
)

@Composable
internal fun rememberBigFormValues(fields: List<BigFormField>): SnapshotStateMap<String, String> =
    remember { mutableStateMapOf<String, String>().apply { fields.forEach { put(it.key, it.initial) } } }

/**
 * 面板里填的一张表
 *
 * 每一项平时是一行普通选项，按确定键才变成输入框，方向键不会困在输入框里。
 * 嫌遥控器打字慢，可以扫码在手机上填。
 * [message] 放在按钮上面，用来说明哪里没填对；表单会暂时换成别的内容时，[values] 要放在外面记着。
 * 给了 [file] 时手机上除了填字，还能选文件
 */
@Composable
internal fun BigForm(
    fields: List<BigFormField>,
    submitLabel: String,
    message: String?,
    busy: Boolean = false,
    values: SnapshotStateMap<String, String> = rememberBigFormValues(fields),
    intro: String? = null,
    file: BigFormFile? = null,
    onSubmit: (Map<String, String>) -> Unit
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var onPhone by remember { mutableStateOf(false) }
    val filled = { fields.all { !it.required || !values[it.key].isNullOrBlank() } }
    if (onPhone) return BigPhoneEntry(bigPhoneForm(fields, values, file), onBack = { onPhone = false }) { entered ->
        onPhone = false
        val complete = values.takeFromPhone(entered.values)
        if (file != null && entered.file != null) return@BigPhoneEntry file.onPicked(entered.file)
        if (complete && filled()) onSubmit(values.toMap())
    }
    val ready = !busy && filled()
    Column(Modifier.keyScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (intro != null) Text(
            intro, style = BigText.body, color = LocalContentColor.current.copy(alpha = 0.8f), modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp)
        )
        BigOptionRow(
            title = stringResource(if (file == null) AppR.string.tv_phone_entry else AppR.string.tv_phone_file),
            summary = stringResource(if (file == null) AppR.string.tv_phone_entry_desc else AppR.string.tv_phone_file_desc),
            icon = Icons.Rounded.QrCode2, enabled = !busy, onClick = { onPhone = true }
        )
        file?.others?.invoke()
        fields.forEach { field ->
            BigFormRow(field, values[field.key].orEmpty(), editing == field.key, onEdit = { if (!busy) editing = field.key }, onDone = {
                values[field.key] = it
                editing = null
            })
        }
        if (message != null) Text(
            message, style = BigText.label, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        BigButton(
            submitLabel, onClick = { if (ready) onSubmit(values.toMap()) }, icon = Icons.Rounded.Check, enabled = ready,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
        // 有的电视键盘浮在屏幕上，不会让出位置；下面垫高一些，正在填的那行才能滚到键盘上面
        if (editing != null) Spacer(Modifier.height(FloatingKeyboardRoom))
    }
}

/**
 * 收下手机上填的。手机上留空的不动，电视上原来填好的还在
 *
 * 返回能不能直接提交。用上了原来的内容就不行，留空也可能是想清掉它，要让用户看一眼
 */
internal fun MutableMap<String, String>.takeFromPhone(entered: Map<String, String>): Boolean {
    val kept = entered.any { (key, value) -> value.isEmpty() && !this[key].isNullOrEmpty() }
    entered.forEach { (key, value) -> if (value.isNotEmpty()) this[key] = value }
    return !kept
}

private val FloatingKeyboardRoom = 300.dp
private const val BytesPerMegabyte = 1024 * 1024

/** 能选文件时，字可以不填 */
@Composable
internal fun bigPhoneForm(fields: List<BigFormField>, filled: Map<String, String>, file: BigFormFile?) = PhoneEntryForm(
    fields.map {
        // 电视上已经填好的，手机上可以留空
        val required = it.required && file == null && filled[it.key].isNullOrBlank()
        PhoneEntryField(it.key, it.text(), it.hint, secret = it.type == KeyboardType.Password, required = required)
    },
    file = file?.let { PhoneEntryFile(stringResource(it.labelRes), stringResource(AppR.string.tv_phone_entry_too_large, MAX_FILE_BYTES / BytesPerMegabyte), it.empty) }
)

@Composable
internal fun BigFormRow(field: BigFormField, value: String, editing: Boolean, onEdit: () -> Unit, onDone: (String) -> Unit) {
    val row = remember { FocusRequester() }
    var returning by remember { mutableStateOf(false) }
    LaunchedEffect(editing) {
        if (!editing && returning) row.requestWhenLaidOut()
        returning = editing
    }
    if (editing) return Column(Modifier.padding(horizontal = 4.dp)) {
        BigLine(field.text(), BigText.label, Modifier.padding(start = 14.dp, bottom = 4.dp), alpha = 0.7f)
        BigTextInput(value, onDone, type = field.type)
    }
    val secret = field.type == KeyboardType.Password
    BigOptionRow(
        title = field.text(),
        summary = value.ifEmpty { field.hint }.let { if (secret && value.isNotEmpty()) "•".repeat(value.length.coerceAtMost(12)) else it },
        onClick = onEdit,
        modifier = Modifier.focusRequester(row)
    )
}
