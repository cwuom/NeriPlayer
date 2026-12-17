package moe.ouom.neriplayer.ui.screen.tab.settings.about.icon

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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

private const val COLUMNS = 5
private const val TAG = "AppIconSheet"

/** 关于页的图标选择面板，点图标先预览，确认后才真正更换 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppIconSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val current = rememberAppIconSelection()
    var draftId by rememberSaveable { mutableStateOf<String?>(null) }
    val draft = appIconDraft(current, draftId)
    val pickImage = rememberCustomIconPicker(onImported = { draftId = null })
    val scrollState = rememberScrollState()
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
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
                draft = draft,
                onSelectPreset = { draftId = appIconDraftId(it) },
                onSelectCustom = { if (current.customImage == null) pickImage() else draftId = appIconDraftId(null) }
            )
            AppIconNote(custom = draft.activeCustomImage != null)
            AppIconActions(
                draft = draft,
                changed = draft != current,
                onReplaceImage = pickImage,
                onApply = {
                    applyAppIcon(context, draft)
                    onDismiss()
                }
            )
        }
    }
}

private fun applyAppIcon(context: Context, draft: AppIconSelection) {
    if (draft.activeCustomImage != null) {
        AppIconStore.selectCustomImage(context)
    } else {
        AppIconStore.selectPreset(context, draft.preset)
    }
    AppFeedback.show(context, context.getString(R.string.app_icon_applied))
}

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
    draft: AppIconSelection,
    onSelectPreset: (AppIconPreset) -> Unit,
    onSelectCustom: () -> Unit
) {
    // 末尾的空位留给自选图片
    val tiles = AppIconPreset.entries + null
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        tiles.chunked(COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { preset ->
                    val target = when {
                        preset != null -> current.copy(preset = preset, useCustomImage = false)
                        current.customImage != null -> current.copy(useCustomImage = true)
                        else -> null
                    }
                    AppIconTile(
                        selection = target,
                        selected = if (preset == null) draft.activeCustomImage != null
                        else draft.activeCustomImage == null && draft.preset == preset,
                        onClick = { if (preset == null) onSelectCustom() else onSelectPreset(preset) },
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val shape = neriRoundedShape(18.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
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
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(neriRoundedShape(14.dp)).background(colors.surfaceContainerHigh),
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
            style = MaterialTheme.typography.labelMedium,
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
    onReplaceImage: () -> Unit,
    onApply: () -> Unit
) {
    val context = LocalContext.current
    val canPin = remember(context) { CustomIconShortcut.isSupported(context) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (draft.activeCustomImage != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HapticOutlinedButton(onClick = onReplaceImage, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.app_icon_replace_image))
                }
                if (canPin) {
                    HapticOutlinedButton(
                        onClick = { CustomIconShortcut.requestPin(context, draft) },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.app_icon_add_to_home)) }
                }
            }
        }
        HapticButton(onClick = onApply, enabled = changed, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(if (changed) R.string.app_icon_apply else R.string.app_icon_in_use))
        }
    }
}

/** 选图、取景、保存一整套流程，返回的函数用来打开系统选图页 */
@Composable
private fun rememberCustomIconPicker(onImported: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<Bitmap?>(null) }
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { source = decodeCustomIcon(context, uri) }
    }
    source?.let { image ->
        AppIconCropDialog(
            image = image,
            onDismiss = { source = null },
            onConfirm = { crop ->
                source = null
                scope.launch { if (importCustomIcon(context, image, crop)) onImported() }
            }
        )
    }
    return { launcher.launchOrShowUnavailable(context, PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
}

private suspend fun decodeCustomIcon(context: Context, uri: Uri): Bitmap? = reportImageFailure(context) {
    CustomIconImage.decode(context, uri)
}

private suspend fun importCustomIcon(context: Context, image: Bitmap, crop: IconCrop): Boolean =
    reportImageFailure(context) {
        AppIconStore.importCustomImage(context) { CustomIconImage.write(image, crop, it) }
    } != null

private suspend fun <T> reportImageFailure(context: Context, action: () -> T): T? = try {
    withContext(Dispatchers.IO) { action() }
} catch (error: IOException) {
    NPLogger.w(TAG, "Custom app icon image failed", error)
    AppFeedback.show(context, context.getString(R.string.app_icon_image_failed))
    null
} catch (error: SecurityException) {
    NPLogger.w(TAG, "Custom app icon image is not accessible", error)
    AppFeedback.show(context, context.getString(R.string.app_icon_image_failed))
    null
}
