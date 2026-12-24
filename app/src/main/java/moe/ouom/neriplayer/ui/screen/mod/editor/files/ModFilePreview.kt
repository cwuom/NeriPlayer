package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.script.ScriptScanner
import moe.ouom.neriplayer.mod.authoring.script.ScriptTokens
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.SheetCardInset
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.screen.mod.editor.rememberCodeColors

/** 只看不改：图片画出来，文字一行行列出来，别的只说种类和大小 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModFilePreview(path: String, file: WorkingFile, onDismiss: () -> Unit) = DensityScaledModalBottomSheet(
    onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface
) {
    Column(Modifier.heightIn(max = rememberSheetContentMaxHeight()).bottomSheetScrollGuard()) {
        SheetHeader(path.substringAfterLast('/'), subtitle = fileSummary(path, file))
        when {
            ModFilePaths.isPicture(path) -> ModPicturePreview(path, file)
            ModCode.isBinary(path) -> ModOtherPreview(path)
            else -> ModTextPreview(path, file, Modifier.weight(1f, fill = false))
        }
    }
}

@Composable
private fun fileSummary(path: String, file: WorkingFile): String =
    listOf(PackPaths.extension(path).uppercase(), fileSize(file.size), path.substringBeforeLast('/', "")).filter(String::isNotEmpty).joinToString(" · ")

@Composable
private fun ModPicturePreview(path: String, file: WorkingFile) {
    val picture by produceState<Pair<Boolean, ModPicture?>>(false to null, file) {
        value = true to withContext(Dispatchers.Default) { decodePicture(file.bytes) }
    }
    val (isRead, shown) = picture
    if (shown == null) return if (isRead) ModOtherPreview(path) else Unit
    Column(
        Modifier.fillMaxWidth().padding(horizontal = SheetCardInset).padding(bottom = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally
    ) {
        Image(
            shown.bitmap.asImageBitmap(), path, Modifier.heightIn(max = 420.dp).clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)), contentScale = ContentScale.Fit
        )
        Text("${shown.width} × ${shown.height}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ModOtherPreview(path: String) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally
) {
    Icon(fileIcon(path), contentDescription = null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
    Text(
        stringResource(CoreCommonR.string.mod_file_no_preview), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 原来的大小，和缩小以后用来显示的图 */
internal class ModPicture(val width: Int, val height: Int, val bitmap: Bitmap)

/** 几千像素的图也只按屏幕看得清的大小解开，不占几十兆内存 */
internal fun decodePicture(bytes: ByteArray): ModPicture? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { ModPicture(bounds.outWidth, bounds.outHeight, it) }
}

internal fun sampleSize(width: Int, height: Int): Int {
    var size = 1
    while (maxOf(width, height) / (size * 2) >= PREVIEW_PIXELS) size *= 2
    return size
}

// ---------- 文字 ----------

@Composable
private fun ModTextPreview(path: String, file: WorkingFile, modifier: Modifier) {
    val colors = rememberCodeColors()
    val lines by produceState(emptyList<AnnotatedString>(), file, colors) {
        value = withContext(Dispatchers.Default) { previewLines(file.text, if (isColored(path)) colors.styles else IntArray(0)) }
    }
    val scheme = MaterialTheme.colorScheme
    LazyColumn(modifier.padding(horizontal = SheetCardInset).clip(RoundedCornerShape(16.dp)).background(scheme.surfaceContainerHighest)) {
        item { Box(Modifier.size(8.dp)) }
        itemsIndexed(lines) { index, line ->
            Row(Modifier.fillMaxWidth().padding(end = 12.dp)) {
                Text(
                    "${index + 1}", Modifier.widthIn(min = 40.dp).padding(end = 10.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace, color = scheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
                Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = scheme.onSurface)
            }
        }
        item { Box(Modifier.size(24.dp)) }
    }
}

private fun isColored(path: String): Boolean = PackPaths.extension(path) in setOf("js", "json", "agsl", "glsl")

/** 分成一行一行，滚到哪里排到哪里。太长的行和太大的文件只取前面一段。[styles] 为空时不着色 */
internal fun previewLines(text: String, styles: IntArray): List<AnnotatedString> {
    val shown = text.take(PREVIEW_CHARS)
    val tokens = if (styles.isEmpty()) ScriptTokens.None else ScriptScanner(shown).scan()
    val lines = ArrayList<AnnotatedString>()
    var from = 0
    while (from <= shown.length) {
        val end = shown.indexOf('\n', from).let { if (it < 0) shown.length else it }
        val cut = minOf(end, from + PREVIEW_LINE_CHARS)
        lines += AnnotatedString(shown.substring(from, cut) + if (cut < end) "…" else "", lineColors(tokens, styles, from, cut))
        from = end + 1
    }
    return lines
}

/** 注释可能从前面几行就开始了，只取落在这一行里的部分 */
private fun lineColors(tokens: ScriptTokens, styles: IntArray, from: Int, end: Int): List<AnnotatedString.Range<SpanStyle>> =
    generateSequence(tokens.firstAfter(from)) { it + 1 }.takeWhile { it < tokens.size && tokens.start(it) < end }.filter { tokens.style(it).colored }.map {
        AnnotatedString.Range(SpanStyle(Color(styles[tokens.style(it).ordinal])), maxOf(tokens.start(it), from) - from, minOf(tokens.end(it), end) - from)
    }.toList()

private const val PREVIEW_PIXELS = 1200
private const val PREVIEW_CHARS = 300_000
private const val PREVIEW_LINE_CHARS = 1_000
