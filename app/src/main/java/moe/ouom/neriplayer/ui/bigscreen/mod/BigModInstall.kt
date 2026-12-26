package moe.ouom.neriplayer.ui.bigscreen.mod

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigForm
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormFile
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.keyScroll
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ModPermissionGroups
import moe.ouom.neriplayer.ui.screen.mod.defaultModGrants
import moe.ouom.neriplayer.ui.screen.mod.modByline
import moe.ouom.neriplayer.ui.screen.mod.modPermissionIcon
import moe.ouom.neriplayer.ui.screen.mod.modPermissionText
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel
import moe.ouom.neriplayer.util.platform.tryLaunch

private const val Address = "address"
private const val ConfirmGuardMillis = 1_000L

/** 三种办法：手机扫码发过来、填链接、从这台设备上选文件。读完只是给用户看，点了安装才会运行 */
@Composable
internal fun BigModInstall(vm: ModsViewModel, address: String = "") = OriginalAppText {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val pick = rememberBigModPicker(vm)
    // 退出去就是不装了，读好的不能再跳出来盖住别的面板
    DisposableEffect(vm) { onDispose(vm::cancelLoading) }
    BigForm(
        fields = remember(address) {
            listOf(BigFormField(Address, CoreCommonR.string.mod_install_url, address, KeyboardType.Uri, hint = "https://"))
        },
        submitLabel = stringResource(CoreCommonR.string.mod_url_load),
        intro = stringResource(CoreCommonR.string.mod_url_hint),
        busy = busy,
        message = null,
        file = BigFormFile(CoreCommonR.string.mod_install_file, others = {
            if (pick != null) BigOptionRow(
                stringResource(CoreCommonR.string.mod_install_file), icon = Icons.Rounded.FolderOpen, enabled = !busy, onClick = pick
            )
        }, empty = stringResource(CoreCommonR.string.mod_problem_header), onPicked = vm::openBytes)
    ) { vm.openUrl(it.getValue(Address).trim()) }
}

/** 电视一般没有选文件的应用，没有时返回空，不摆一个点了没用的按钮 */
@Composable
private fun rememberBigModPicker(vm: ModsViewModel): (() -> Unit)? {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::openFile) }
    return remember(context, picker) { if (canPickFiles(context)) ({ picker.tryLaunch(arrayOf("*/*")) }) else null }
}

/** 有的电视系统塞了一个空壳来接这个动作，打开只会说“没有可用的应用” */
private fun canPickFiles(context: Context): Boolean {
    val request = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
    val handler = request.resolveActivity(context.packageManager) ?: return false
    return "stub" !in handler.packageName
}

/** 读好的模组在这里等用户决定，它自己弹出来 */
@Composable
internal fun BigModConfirmHost(vm: ModsViewModel) {
    val panels = LocalBigScreen.current.panels
    val preview = vm.preview.collectAsStateWithLifecycle().value ?: return
    val byline = modByline(preview.manifest)
    // 面板都关了才读好的，说明用户已经不想装了
    LaunchedEffect(preview) { if (panels.content == null) vm.dismissPreview() else panels.show(preview.manifest.name, byline) { BigModConfirm(vm, preview) } }
}

/** 按钮一直在最上面，权限再多也不用走到最后才能决定 */
@Composable
internal fun BigModConfirm(vm: ModsViewModel, preview: ModInstallPreview) = OriginalAppText {
    val panels = LocalBigScreen.current.panels
    // 不看了就当没装；这时可能已经换成了下一个，不能把它也丢掉
    DisposableEffect(preview) { onDispose { if (vm.preview.value === preview) vm.dismissPreview() } }
    var grants by remember(preview) { mutableStateOf(defaultModGrants(preview)) }
    val guard = rememberBigConfirmGuard(preview)
    val ready by animateFloatAsState(if (guard.armed) 1f else 0.45f, NeriMotion.smooth(), label = "mod-confirm")
    Column(guard.watch) {
        if (preview.manifest.description.isNotBlank()) BigModNote(preview.manifest.description, maxLines = 3)
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(
                stringResource(if (preview.isUpdate) CoreCommonR.string.mod_action_update else CoreCommonR.string.mod_action_install),
                icon = Icons.Rounded.Check, colors = BigSurfaceDefaults.accent(), modifier = Modifier.weight(1.4f).graphicsLayer { alpha = ready },
                onClick = {
                    if (guard.allows()) {
                        vm.install(preview, grants)
                        panels.close()
                    }
                }
            )
            BigButton(stringResource(CoreCommonR.string.action_cancel), onClick = panels::close, modifier = Modifier.weight(1f))
        }
        Column(Modifier.keyScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BigModWarnings(preview)
            BigModPermissions(
                preview.manifest, preview.manifest.networkHosts, granted = { it in grants }, isNew = { preview.isUpdate && it in preview.newPermissions }
            ) { permission, granted ->
                val fresh = guard.allows()
                if (!granted) grants -= permission else if (fresh) grants += permission
            }
        }
    }
}

/**
 * 链接读得慢，等的时候多按的那几下确定不能算同意，字都还没看见
 *
 * 按钮亮了以后重新按下去的才算；没亮就按住、亮了才松手的不算，从上一页一直按到这里的也不算。
 * 还在连着按的话，就一直等到停手
 */
@Stable
internal class BigConfirmGuard {
    var armed by mutableStateOf(false)

    /** 没亮时按了几次 */
    var early by mutableIntStateOf(0)
        private set

    /** 这一下是在按钮亮了以后按下去的吗，读屏软件直接点的时候为空 */
    private var fresh: Boolean? = null

    private fun pressed() {
        fresh = armed
        if (!armed) early++
    }

    val watch = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.key !in ConfirmKeys) return@onPreviewKeyEvent false
        val held = event.nativeKeyEvent.repeatCount > 0
        if (!held) pressed()
        // 在别处按下、按到这里才开始重复的，按钮会当成新的一下，不能交给它
        held && fresh == null
    }.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pressed()
        }
    }

    fun allows(): Boolean = (fresh ?: armed).also { fresh = null }
}

/** 打开以后过一秒才亮，没亮时又按了就重新等 */
@Composable
internal fun rememberBigConfirmGuard(key: Any?): BigConfirmGuard {
    val guard = remember(key) { BigConfirmGuard() }
    LaunchedEffect(guard, guard.early) {
        delay(ConfirmGuardMillis)
        guard.armed = true
    }
    return guard
}

private val ConfirmKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar)

@Composable
private fun BigModWarnings(preview: ModInstallPreview) {
    BigModNote(stringResource(CoreCommonR.string.mod_confirm_notice))
    if (preview.manifest.kind == ModKind.Lx) BigModNote(stringResource(CoreCommonR.string.mod_confirm_lx))
    if (preview.isUpdate && preview.newHosts.isNotEmpty()) BigModNote(
        stringResource(CoreCommonR.string.mod_new_hosts, preview.newHosts.joinToString("、")), warning = true
    )
}

/** 要留意的排在前面 */
@Composable
internal fun BigModPermissions(
    manifest: ModManifest, hosts: List<String>, granted: (ModPermission) -> Boolean, isNew: (ModPermission) -> Boolean = { false },
    onChange: (ModPermission, Boolean) -> Unit
) {
    if (manifest.requestedPermissions.isEmpty()) return BigModNote(stringResource(CoreCommonR.string.mod_permissions_none))
    val groups = remember(manifest) { ModPermissionGroups(manifest) }
    listOf(CoreCommonR.string.mod_permissions_risky to groups.risky, CoreCommonR.string.mod_permissions_ordinary to groups.ordinary)
        .forEach { (title, permissions) ->
            if (permissions.isNotEmpty()) BigModHeading(stringResource(title))
            permissions.forEach { BigModPermission(it, hosts, granted(it), isNew(it)) { on -> onChange(it, on) } }
        }
}

/** 联网权限下面写明会访问哪些网址，一个也不能省 */
@Composable
private fun BigModPermission(permission: ModPermission, hosts: List<String>, granted: Boolean, isNew: Boolean, onChange: (Boolean) -> Unit) {
    val text = remember(permission, hosts) { modPermissionText(permission, hosts) }
    BigOptionRow(
        title = stringResource(text.title), summary = stringResource(text.description),
        value = if (isNew) stringResource(CoreCommonR.string.mod_permission_new) else null,
        icon = modPermissionIcon(permission), switched = granted, onClick = { onChange(!granted) }
    )
    if (permission == ModPermission.Network && hosts.isNotEmpty() && NetworkRule.ANY !in hosts) BigModNote(hosts.joinToString("、"))
}
