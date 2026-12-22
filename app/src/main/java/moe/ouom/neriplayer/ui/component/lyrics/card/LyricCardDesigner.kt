package moe.ouom.neriplayer.ui.component.lyrics.card

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.component.overlay.DialogActionTextButton
import moe.ouom.neriplayer.ui.component.overlay.DialogButtonHeight
import moe.ouom.neriplayer.ui.component.overlay.FilledDialogActionButton
import moe.ouom.neriplayer.ui.component.overlay.OverlayNotice
import moe.ouom.neriplayer.ui.component.overlay.SheetActionBar
import moe.ouom.neriplayer.ui.component.overlay.SheetCardInset
import moe.ouom.neriplayer.ui.component.overlay.SheetSecondaryButton
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.i18n.describeFailure
import moe.ouom.neriplayer.util.media.saveBitmapToPictures

private const val PreviewWidth = 720
private const val ExportWidth = 1440
private const val LongExportWidth = 1080

/** 比这更瘦长的图片在预览里按宽度显示、可以上下滑，否则字小得看不清。 */
private const val LongCardRatio = 0.5f
private const val LongExportRatio = 1f / 3f
private const val StyleSaveDelayMs = 200L
private val SectionGap = 12.dp

/** 样式、图片和正在做的事。界面上的按钮都从这里取状态。 */
private class LyricCardDesign(initial: LyricCardStyle, picture: String?) {
    var style by mutableStateOf(initial)
    var picture by mutableStateOf(picture)
    var busy by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
    var savedStyle by mutableStateOf<Pair<LyricCardStyle, String?>?>(null)

    val saved: Boolean get() = savedStyle == style to picture

    fun change(next: LyricCardStyle) {
        style = next
        notice = null
    }

    fun use(next: String?) {
        picture = next
        notice = null
    }

    companion object {
        val Saver = Saver<LyricCardDesign, List<String?>>(
            save = { listOf(it.style.encode(), it.picture) },
            restore = { LyricCardDesign(LyricCardStyle.decode(it[0].orEmpty()), it[1]) }
        )
    }
}

/**
 * 制作歌词图片：上面是实时预览，下面选版式和调细节。
 * [onShare] 负责把画好的图片交出去；[onStyleChange] 用来记住这次的样式。
 */
@Composable
internal fun LyricCardDesigner(
    content: LyricCardContent,
    coverUrl: String?,
    initialStyle: LyricCardStyle,
    maxHeight: Dp,
    twoPane: Boolean,
    onStyleChange: (LyricCardStyle) -> Unit,
    onShare: suspend (Bitmap) -> Unit,
    onBack: () -> Unit
) {
    val design = rememberSaveable(saver = LyricCardDesign.Saver) { LyricCardDesign(initialStyle, null) }
    val picture = design.picture
    val assets by rememberLyricCardAssets(picture?.toUri() ?: coverUrl?.takeIf(String::isNotBlank))
    val preview by rememberLyricCard(content, design.style, assets, PreviewWidth)
    val pictureFailed = stringResource(CoreCommonR.string.lyric_card_picture_failed)
    val saveStyle by rememberUpdatedState(onStyleChange)

    BackHandler(onBack = onBack)
    var savedStyle by remember { mutableStateOf(initialStyle) }
    val saveChanges = {
        if (design.style != savedStyle) {
            savedStyle = design.style
            saveStyle(design.style)
        }
    }
    LaunchedEffect(design.style) {
        delay(StyleSaveDelayMs)
        saveChanges()
    }
    // 刚改完就返回或分享时，等不到上面的延时
    DisposableEffect(Unit) { onDispose(saveChanges) }
    LaunchedEffect(assets) {
        if (picture != null && assets != null && assets?.art == null) design.notice = pictureFailed
    }

    Column(Modifier.heightIn(max = maxHeight)) {
        DesignerHeader(changed = design.style != LyricCardStyle(), onBack) { design.change(LyricCardStyle()) }
        if (twoPane) {
            Row(Modifier.weight(1f)) {
                CardPreview(preview?.bitmap, Modifier.weight(0.8f).fillMaxHeight().padding(start = SheetCardInset))
                DesignerOptions(design, content, assets, Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            CardPreview(preview?.bitmap, Modifier.fillMaxWidth().height(maxHeight * 0.42f).padding(horizontal = SheetCardInset))
            DesignerOptions(design, content, assets, Modifier.weight(1f, fill = false).padding(top = 14.dp))
        }
        DesignerNotice(design.notice, preview)
        DesignerActions(design, content, assets, preview?.takeIf { !it.cut }?.bitmap, onShare)
    }
}

@Composable
private fun DesignerHeader(changed: Boolean, onBack: () -> Unit, onReset: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, bottom = 10.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(CoreCommonR.string.action_back))
        }
        Text(
            text = stringResource(CoreCommonR.string.lyric_card_make),
            modifier = Modifier.weight(1f).padding(start = 2.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (changed) {
            DialogActionTextButton(onClick = onReset) { Text(stringResource(CoreCommonR.string.toolbar_reset)) }
        }
    }
}

/** 图片为了放全歌词而加长时说一声；连加长也放不下就请人少选几行，不交出残缺的图片。 */
@Composable
private fun DesignerNotice(problem: String?, card: RenderedLyricCard?) {
    val modifier = Modifier.padding(horizontal = SheetCardInset).padding(top = 10.dp)
    when {
        card?.cut == true -> OverlayNotice(stringResource(CoreCommonR.string.lyric_card_too_long), modifier)
        problem != null -> OverlayNotice(problem, modifier)
        card?.grown == true -> Text(
            text = stringResource(CoreCommonR.string.lyric_card_grown),
            modifier = modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CardPreview(card: Bitmap?, modifier: Modifier) {
    Box(modifier.padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        if (card == null) return@Box
        val image = remember(card) { card.asImageBitmap() }
        val description = stringResource(CoreCommonR.string.lyric_card_preview)
        val ratio = card.width.toFloat() / card.height
        val shape = neriRoundedShape(12.dp)
        val edge = Modifier.border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), shape)
        if (ratio >= LongCardRatio) {
            Image(
                image, description,
                Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = true).shadow(10.dp, shape).clip(shape).then(edge),
                contentScale = ContentScale.FillBounds
            )
        } else {
            Box(
                Modifier
                    .aspectRatio(0.72f, matchHeightConstraintsFirst = true)
                    .shadow(10.dp, shape)
                    .clip(shape)
                    .then(edge)
                    .bottomSheetScrollGuard()
                    .verticalScroll(rememberScrollState())
            ) {
                Image(image, description, Modifier.fillMaxWidth().aspectRatio(ratio), contentScale = ContentScale.FillBounds)
            }
        }
    }
}

@Composable
private fun DesignerOptions(
    design: LyricCardDesign,
    content: LyricCardContent,
    assets: LyricCardAssets?,
    modifier: Modifier
) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val thumbnails = rememberLyricCardThumbnails(content, design.style, assets)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) design.use(uri.toString())
    }
    Column(
        modifier = modifier
            .sheetEdgeFade(
                color = MaterialTheme.colorScheme.surface,
                hiddenAbove = { scroll.value },
                hiddenBelow = { scroll.maxValue - scroll.value }
            )
            .bottomSheetScrollGuard()
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(SectionGap)
    ) {
        LyricCardThemeStrip(design.style.theme, thumbnails, { design.change(design.style.withTheme(it)) })
        LyricCardLookOptions(
            style = design.style,
            assets = assets,
            ownPicture = design.picture != null,
            onStyleChange = design::change,
            onPickPicture = {
                picker.launchOrShowUnavailable(
                    context, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onResetPicture = { design.use(null) }
        )
        LyricCardTextOptions(design.style, design::change)
        LyricCardContentOptions(design.style, content.lines.any { !it.translation.isNullOrBlank() }, design::change)
    }
}

@Composable
private fun DesignerActions(
    design: LyricCardDesign,
    content: LyricCardContent,
    assets: LyricCardAssets?,
    preview: Bitmap?,
    onShare: suspend (Bitmap) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val ready = assets != null && preview != null && !design.busy

    fun export(use: suspend (Bitmap) -> Unit) {
        if (assets == null || preview == null || design.busy) return
        val style = design.style
        design.busy = true
        design.notice = null
        scope.launch {
            val long = preview.width.toFloat() / preview.height < LongExportRatio
            val card = drawCard(content, style, assets, if (long) LongExportWidth else ExportWidth)
            if (card?.cut == true) {
                // 刚改完样式时预览还是上一张，放不放得下要看真正导出的这一张
                design.notice = resources.getString(CoreCommonR.string.lyric_card_too_long)
            } else {
                runCatching { use(requireNotNull(card) { "lyric card was not rendered" }.bitmap) }
                    .logFailure("LyricCard") { "Export lyric card failed: theme=${style.theme.id}" }
                    .onFailure { design.notice = resources.getString(CoreCommonR.string.lyric_share_card_failed) }
            }
            design.busy = false
        }
    }
    fun save() {
        val current = design.style to design.picture
        export { card ->
            saveBitmapToPictures(context, card, listOf(content.title, content.artist).filter(String::isNotBlank).joinToString(" - "))
                .onSuccess { design.savedStyle = current }
                .onFailure {
                    design.notice = resources.getString(CoreCommonR.string.lyric_card_save_failed, resources.describeFailure(it))
                }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save() else design.notice = resources.getString(CoreCommonR.string.lyric_card_save_permission)
    }

    SheetActionBar {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetSecondaryButton(
                onClick = {
                    if (context.needsStoragePermission()) permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    else save()
                },
                modifier = Modifier.weight(1f),
                enabled = ready && !design.saved
            ) {
                ActionLabel(
                    if (design.saved) Icons.Rounded.Check else Icons.Outlined.FileDownload,
                    stringResource(if (design.saved) CoreCommonR.string.lyric_card_saved else CoreCommonR.string.lyric_card_save)
                )
            }
            FilledDialogActionButton(
                onClick = { export(onShare) },
                modifier = Modifier.weight(1f).heightIn(min = DialogButtonHeight),
                enabled = ready
            ) { ActionLabel(Icons.Outlined.Share, stringResource(CoreCommonR.string.action_share)) }
        }
    }
}

@Composable
private fun ActionLabel(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, Modifier.size(20.dp))
        Text(text, Modifier.padding(start = 8.dp), maxLines = 1)
    }
}

/** 安卓 9 及更早写相册要存储权限，之后的系统不用。 */
private fun Context.needsStoragePermission(): Boolean =
    Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
