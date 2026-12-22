package moe.ouom.neriplayer.ui.screen.mod.create

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.icon.ModNumberedStep
import moe.ouom.neriplayer.ui.screen.mod.modPermissionIcon
import moe.ouom.neriplayer.ui.screen.mod.modPermissionText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateForm
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateViewModel

@Composable
private fun ModStepPage(content: @Composable ColumnScope.() -> Unit) = Box(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter
) {
    Column(
        Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), content = content
    )
}

@Composable
private fun ModStepCard(title: Int, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Surface(
    modifier.fillMaxWidth(), CARD, MaterialTheme.colorScheme.surfaceContainerLow
) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        content()
    }
}

// ---------- 它能做什么 ----------

@Composable
internal fun ModAboutPage(starter: ModStarter, create: ModCreateViewModel) = ModStepPage {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        ModAvatar(starter.manifest, 76.dp, Modifier.avatarFlight(starter.key))
        Text(starter.manifest.name, style = MaterialTheme.typography.headlineSmall)
        Text(
            starter.manifest.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
    ModStepCard(CoreCommonR.string.mod_create_result) { Text(starter.result, style = MaterialTheme.typography.bodyMedium) }
    ModStepCard(CoreCommonR.string.mod_create_needs) {
        if (starter.needs.isEmpty()) Text(stringResource(CoreCommonR.string.mod_create_needs_none), style = MaterialTheme.typography.bodyMedium)
        starter.needs.forEach { ModBullet(Icons.Outlined.TaskAlt, it) }
    }
    ModTodoCard(create)
    ModPermissionCard(starter)
}

@Composable
private fun ModBullet(icon: ImageVector, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Icon(icon, null, Modifier.padding(top = 1.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
}

/** 代码里写着 TODO 的那几处，创建之前就让人知道要改什么 */
@Composable
private fun ModTodoCard(create: ModCreateViewModel, modifier: Modifier = Modifier) = ModStepCard(CoreCommonR.string.mod_create_todos, modifier) {
    val todos = remember(create.chosen, create.form) { create.todos() }
    todos.forEachIndexed { index, todo -> ModNumberedStep(index + 1, todo.name) }
    Text(
        stringResource(CoreCommonR.string.mod_create_todos_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ModPermissionCard(starter: ModStarter, modifier: Modifier = Modifier) {
    if (starter.permissions.isEmpty()) return
    ModStepCard(CoreCommonR.string.mod_create_permissions, modifier) {
        starter.permissions.forEach { permission -> ModPermissionLine(permission, starter.manifest.networkHosts) }
    }
}

@Composable
private fun ModPermissionLine(permission: ModPermission, hosts: List<String>) {
    val text = modPermissionText(permission, hosts)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(modPermissionIcon(permission), null, Modifier.padding(top = 2.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            Text(stringResource(text.title), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(text.description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------- 名字、作者和标识 ----------

@Composable
internal fun ModNamePage(starter: ModStarter, form: ModCreateForm, onChange: (ModCreateForm) -> Unit) = ModStepPage {
    ModCreatePreview(starter, form)
    ModFormField(form.name, CoreCommonR.string.mod_create_name, CoreCommonR.string.mod_create_name_hint, starter.manifest.name) {
        onChange(form.copy(name = it))
    }
    ModFormField(
        form.description, CoreCommonR.string.mod_create_description, CoreCommonR.string.mod_create_description_hint, starter.manifest.description
    ) { onChange(form.copy(description = it)) }
    ModFormField(form.author, CoreCommonR.string.mod_create_author, CoreCommonR.string.mod_create_author_hint) { onChange(form.copy(author = it)) }
    // 洛雪脚本的标识由名字和作者算出来，没有地方可以写
    if (starter.hasIcon) ModIdField(starter, form, onChange)
}

@Composable
private fun ModIdField(starter: ModStarter, form: ModCreateForm, onChange: (ModCreateForm) -> Unit) = Column(Modifier.animateContentSize()) {
    ModFormField(
        form.id, CoreCommonR.string.mod_create_id, if (form.idIsValid) CoreCommonR.string.mod_create_id_hint else CoreCommonR.string.mod_create_id_wrong,
        "com.example.mod", KeyboardType.Ascii, warning = !form.idIsValid
    ) { onChange(form.copy(id = it.trim())) }
    val suggested = form.suggestedId(starter)
    if (suggested != null && suggested != form.id) MiuixSettingsTextButton({ onChange(form.copy(id = suggested)) }) {
        Text(stringResource(CoreCommonR.string.mod_create_id_suggest, suggested), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}

/** 做出来以后在列表里的样子，边填边变 */
@Composable
internal fun ModCreatePreview(starter: ModStarter, form: ModCreateForm) {
    val manifest = form.manifest(starter)
    Surface(Modifier.fillMaxWidth(), CARD, MaterialTheme.colorScheme.surfaceContainerLow) {
        ModRow(
            manifest.name, Modifier.animateContentSize(), listOf(manifest.author.trim(), manifest.description).filter(String::isNotBlank).joinToString(" · "),
            leading = { ModAvatar(manifest, 48.dp, Modifier.avatarFlight(starter.key)) }
        )
    }
}

@Composable
private fun ModFormField(
    value: String, label: Int, hint: Int, placeholder: String = "", keyboard: KeyboardType = KeyboardType.Text, warning: Boolean = false,
    onChange: (String) -> Unit
) = Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
    MiuixSettingsTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Next),
        placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder, maxLines = 1) })
    )
    Text(
        stringResource(hint), Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall,
        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

// ---------- 网站 ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModSitePage(form: ModCreateForm, onChange: (ModCreateForm) -> Unit) = ModStepPage {
    ModCreateNote(CoreCommonR.string.mod_create_site_why)
    ModFormField(
        form.hosts, CoreCommonR.string.mod_create_hosts,
        if (form.hostsAreValid) CoreCommonR.string.mod_create_hosts_hint else CoreCommonR.string.mod_create_hosts_wrong,
        "https://api.example.com/search", KeyboardType.Uri, warning = !form.hostsAreValid
    ) { onChange(form.copy(hosts = it)) }
    FlowRow(
        Modifier.fillMaxWidth().animateContentSize(NeriMotion.smooth()), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) { form.hostList().forEach { ModHostChip(it) } }
    ModStepCard(CoreCommonR.string.mod_create_site_forms) {
        ModHostExample("api.example.com", CoreCommonR.string.mod_create_site_one)
        ModHostExample("*.example.com", CoreCommonR.string.mod_create_site_all)
        ModHostExample("192.168.1.5:8080", CoreCommonR.string.mod_create_site_lan)
    }
    ModCreateNote(CoreCommonR.string.mod_create_site_later)
}

@Composable
private fun ModHostChip(host: String) {
    val colors = MaterialTheme.colorScheme
    val valid = NetworkRule.parse(host) != null
    Surface(shape = CircleShape, color = if (valid) colors.primary.copy(alpha = 0.12f) else colors.errorContainer) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(if (valid) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, null, Modifier.size(16.dp), tint = if (valid) colors.primary else colors.error)
            Text(host, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun ModHostExample(host: String, meaning: Int) = Column {
    Text(host, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    Text(stringResource(meaning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------- 检查 ----------

@Composable
internal fun ModReviewPage(starter: ModStarter, create: ModCreateViewModel) = ModStepPage {
    // 一张接一张浮上来，让人按顺序看
    val entrance = remember { ModEntrance() }
    ModCreatePreview(starter, create.form)
    ModTodoCard(create, Modifier.rise(entrance, 3))
    ModStepCard(CoreCommonR.string.mod_create_after, Modifier.rise(entrance, 5)) {
        val steps = listOf(
            CoreCommonR.string.mod_create_after_edit, CoreCommonR.string.mod_create_after_install, CoreCommonR.string.mod_create_after_try,
            CoreCommonR.string.mod_create_after_share
        )
        steps.forEachIndexed { index, step -> ModNumberedStep(index + 1, stringResource(step)) }
    }
    ModPermissionCard(starter, Modifier.rise(entrance, 7))
}
