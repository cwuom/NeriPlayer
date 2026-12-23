package moe.ouom.neriplayer.ui.screen.tab.settings.about.icon

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.appicon.CustomIconImage
import moe.ouom.neriplayer.core.appicon.CustomIconShortcut
import moe.ouom.neriplayer.core.appicon.IconCrop
import moe.ouom.neriplayer.ui.component.appicon.AppIconImage
import moe.ouom.neriplayer.ui.component.appicon.rememberAppIcon
import moe.ouom.neriplayer.ui.component.appicon.rememberAppIconSelection
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticOutlinedButton
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

private const val COLUMNS = 5
private const val TAG = "AppIconSheet"

/** 关于页的图标选择面板，点图标先预览，确认后才真正更换 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppIconSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val appliedMessage = stringResource(R.string.app_icon_applied)
    val current = rememberAppIconSelection()
    val scope = rememberStorageSafeScope()
    var draftId by rememberSaveable { mutableStateOf<String?>(null) }
    var stagedPath by rememberSaveable { mutableStateOf<String?>(null) }
    var applying by remember { mutableStateOf(false) }
    val staged = remember(current, stagedPath) { usableStagedIcon(current, stagedPath) }
    val draft = appIconDraft(current, draftId, staged)
    val pickImage = rememberCustomIconPicker(
        onStaged = { image ->
            stagedPath?.let { File(it).delete() }
            stagedPath = image.path
            draftId = appIconDraftId(null)
        }
    )
    val busy = applying || pickImage.busy
    val close = {
        if (!applying) staged?.delete()
        onDismiss()
    }
    val scrollState = rememberScrollState()
    DensityScaledModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .bottomSheetScrollGuard { scrollState.value == 0 }
                .verticalScroll(scrollState)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
                .widthIn(max = 560.dp)
                .align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            AppIconPreview(draft)
            AppIconGrid(
                current = current,
                custom = customIconDraft(current, staged),
                draft = draft,
                enabled = !busy,
                onSelectPreset = { draftId = appIconDraftId(it) },
                onSelectCustom = { draftId = appIconDraftId(null) },
                onPickImage = pickImage.open
            )
            AppIconNote(custom = draft.activeCustomImage != null)
            AppIconActions(
                draft = draft,
                changed = draft != current,
                enabled = !busy,
                onReplaceImage = pickImage.open,
                onApply = {
                    if (draft.activeCustomImage == null) {
                        AppIconStore.selectPreset(context, draft.preset)
                        AppFeedback.show(context, appliedMessage)
                        close()
                    } else {
                        // 面板留着，图片启用以后才能添加到桌面
                        applying = true
                        scope.launch {
                            if (applyCustomIcon(context, staged)) {
                                stagedPath = null
                                draftId = null
                                AppFeedback.show(context, appliedMessage)
                            }
                            applying = false
                        }
                    }
                }
            )
        }
    }
}

/** 点哪个就立刻换成哪个，没有预览和确认；引导页用 */
@Composable
internal fun AppIconQuickPicker() {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val current = rememberAppIconSelection()
    val pickImage = rememberCustomIconPicker(onStaged = { applyCustomIcon(context, it) })
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        AppIconGrid(
            current = current,
            custom = customIconDraft(current, staged = null),
            draft = current,
            enabled = !pickImage.busy,
            onSelectPreset = { AppIconStore.selectPreset(context, it) },
            // 已经在用自选图片时再点一次就是想换一张
            onSelectCustom = {
                if (current.useCustomImage) pickImage.open()
                else scope.launch { pickImage.whileBusy { applyCustomIcon(context, staged = null) } }
            },
            onPickImage = pickImage.open
        )
        if (current.activeCustomImage != null) {
            AppIconNote(custom = true)
            AddIconToHomeButton(current, enabled = !pickImage.busy, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 系统不支持固定快捷方式时没有这个按钮 */
@Composable
private fun AddIconToHomeButton(icon: AppIconSelection, enabled: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    if (!remember(context) { CustomIconShortcut.isSupported(context) }) return
    HapticOutlinedButton(onClick = { CustomIconShortcut.requestPin(context, icon) }, enabled = enabled, modifier = modifier) {
        Text(stringResource(R.string.app_icon_add_to_home))
    }
}

/** [staged] 为空时重新启用之前的图片 */
private suspend fun applyCustomIcon(context: Context, staged: File?): Boolean =
    reportImageFailure(context, R.string.app_icon_save_failed) {
        if (staged != null) AppIconStore.useStagedImage(context, staged) else AppIconStore.selectCustomImage(context)
    } != null

@Composable
private fun AppIconPreview(draft: AppIconSelection) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        AppIconImage(icon = rememberAppIcon(draft), size = 84.dp, modifier = Modifier.size(84.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(draft.titleRes),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(draft.descriptionRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AppIconGrid(
    current: AppIconSelection,
    custom: AppIconSelection?,
    draft: AppIconSelection,
    enabled: Boolean,
    onSelectPreset: (AppIconPreset) -> Unit,
    onSelectCustom: () -> Unit,
    onPickImage: () -> Unit
) {
    // 末尾的空位留给自选图片
    val tiles = AppIconPreset.entries + null
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        tiles.chunked(COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { preset ->
                    val target = if (preset != null) current.copy(preset = preset, useCustomImage = false) else custom
                    AppIconTile(
                        selection = target,
                        selected = if (preset == null) draft.activeCustomImage != null
                        else draft.activeCustomImage == null && draft.preset == preset,
                        enabled = enabled,
                        onClick = {
                            when {
                                preset != null -> onSelectPreset(preset)
                                custom != null -> onSelectCustom()
                                else -> onPickImage()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** [selection] 为空表示还没有导入过图片，点击后去选图 */
@Composable
private fun AppIconTile(
    selection: AppIconSelection?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val shape = neriRoundedShape(18.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 72.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .border(2.dp, if (selected) colors.primary else Color.Transparent, shape)
                .padding(5.dp),
            contentAlignment = Alignment.Center
        ) {
            if (selection != null) {
                AppIconImage(icon = rememberAppIcon(selection), size = 56.dp, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
            } else {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(neriRoundedShape(14.dp)).background(colors.onSurface.copy(alpha = 0.08f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddPhotoAlternate,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
        Text(
            text = stringResource(selection?.titleRes ?: R.string.app_icon_custom),
            // 一排五个，格子窄，长的名字缩小一点而不是截断
            autoSize = TextAutoSize.StepBased(
                minFontSize = 8.sp,
                maxFontSize = MaterialTheme.typography.labelMedium.fontSize
            ),
            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp),
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AppIconNote(custom: Boolean) {
    Text(
        text = stringResource(if (custom) R.string.app_icon_note_custom else R.string.app_icon_note_preset),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun AppIconActions(
    draft: AppIconSelection,
    changed: Boolean,
    enabled: Boolean,
    onReplaceImage: () -> Unit,
    onApply: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (draft.activeCustomImage != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HapticOutlinedButton(onClick = onReplaceImage, enabled = enabled, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.app_icon_replace_image))
                }
                // 快捷方式跟着正在使用的图片更新，没有启用的图片放上去会对不上
                AddIconToHomeButton(draft, enabled = !changed, modifier = Modifier.weight(1f))
            }
        }
        HapticButton(onClick = onApply, enabled = changed && enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(if (changed) R.string.app_icon_apply else R.string.app_icon_in_use))
        }
    }
}

/** 选图、取景、存成草稿一整套流程；[busy] 时图片还在处理，先不让用户改选，免得晚到的结果盖掉后来的选择 */
@Stable
private class CustomIconPicker(val open: () -> Unit, private val work: MutableIntState) {
    val busy: Boolean get() = work.intValue > 0

    suspend fun whileBusy(block: suspend () -> Unit) {
        work.intValue++
        try {
            block()
        } finally {
            work.intValue--
        }
    }
}

@Composable
private fun rememberCustomIconPicker(onStaged: suspend (File) -> Unit): CustomIconPicker {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    var source by remember { mutableStateOf<Bitmap?>(null) }
    val work = remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { source = decodeCustomIcon(context, uri) }
    }
    val picker = CustomIconPicker(
        open = { launcher.launchOrShowUnavailable(context, PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
        work = work
    )
    source?.let { image ->
        AppIconCropDialog(
            image = image,
            onDismiss = { source = null },
            onConfirm = { crop ->
                source = null
                scope.launch { picker.whileBusy { stageCustomIcon(context, image, crop)?.let { onStaged(it) } } }
            }
        )
    }
    return picker
}

private suspend fun decodeCustomIcon(context: Context, uri: Uri): Bitmap? = reportImageFailure(context) {
    CustomIconImage.decode(context, uri)
}

private suspend fun stageCustomIcon(context: Context, image: Bitmap, crop: IconCrop): File? =
    reportImageFailure(context) {
        AppIconStore.stageCustomImage(context) { CustomIconImage.write(image, crop, it) }
    }

private suspend fun <T> reportImageFailure(
    context: Context,
    @StringRes message: Int = R.string.app_icon_image_failed,
    action: () -> T
): T? = try {
    withContext(Dispatchers.IO) { action() }
} catch (error: IOException) {
    NPLogger.w(TAG, "Custom app icon image failed", error)
    AppFeedback.show(context, context.getString(message))
    null
} catch (error: SecurityException) {
    NPLogger.w(TAG, "Custom app icon image is not accessible", error)
    AppFeedback.show(context, context.getString(message))
    null
}
