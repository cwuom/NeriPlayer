package moe.ouom.neriplayer.ui.screen.mod.icon

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.authoring.icon.SvgException
import moe.ouom.neriplayer.mod.authoring.icon.SvgIcon
import moe.ouom.neriplayer.mod.authoring.icon.SvgProblem
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconArt
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconImage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.theme.NeriMotion

internal enum class ModIconOrigin(val title: Int) {
    Library(CoreCommonR.string.mod_icon_library),
    Own(CoreCommonR.string.mod_icon_own),
    Letter(CoreCommonR.string.mod_icon_letter)
}

/** 选图标时的状态，模组自己的图标和导航栏的图标共用 */
@Stable
internal class ModIconChooserState(val origins: List<ModIconOrigin>, val glyphs: List<ModGlyph>, val chinese: Boolean) {
    var origin by mutableStateOf(ModIconOrigin.Library)
    var query by mutableStateOf("")

    /** 上一次导入的图标，或者它为什么用不了 */
    var imported by mutableStateOf<SvgIcon?>(null)
        private set
    var problem by mutableStateOf<SvgProblem?>(null)
        private set

    fun read(source: String): SvgIcon? {
        val icon = try {
            SvgIcon.read(source)
        } catch (error: SvgException) {
            problem = error.problem
            null
        }
        imported = icon
        if (icon != null) problem = null
        return icon
    }
}

internal class ModIconActions(val onGlyph: (ModGlyph) -> Unit, val onOwn: (SvgIcon) -> Unit, val onLetter: () -> Unit = {})

/** 图标库、自己的图标，或者只用名字的第一个字。放在一个网格里，图标多也只画看得见的 */
internal fun LazyGridScope.modIconChooser(state: ModIconChooserState, isSelected: (ModGlyph) -> Boolean, actions: ModIconActions) {
    if (state.origins.size > 1) wide("origins") {
        CleanSegmentedTabs(
            state.origins.map { stringResource(it.title) }, state.origins.indexOf(state.origin), { index ->
                state.origin = state.origins[index]
                if (state.origin == ModIconOrigin.Letter) actions.onLetter()
            }, Modifier.padding(vertical = 4.dp)
        )
    }
    when (state.origin) {
        ModIconOrigin.Library -> library(state, isSelected, actions.onGlyph)
        ModIconOrigin.Own -> wide("own") { ModOwnIcon(state, actions.onOwn) }
        ModIconOrigin.Letter -> wide("letter") { ModIconNote(stringResource(CoreCommonR.string.mod_icon_letter_desc)) }
    }
}

internal fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

private fun LazyGridScope.library(state: ModIconChooserState, isSelected: (ModGlyph) -> Boolean, onPick: (ModGlyph) -> Unit) {
    wide("search") {
        MiuixSettingsTextField(
            state.query, { state.query = it }, Modifier.padding(bottom = 4.dp), singleLine = true,
            placeholder = { Text(stringResource(CoreCommonR.string.mod_icon_search)) }, leadingIcon = { Icon(Icons.Outlined.Search, null) }
        )
    }
    val found = state.glyphs.filter { it.matches(state.query) }
    if (found.isEmpty() && state.glyphs.isNotEmpty()) wide("nothing") { ModIconNote(stringResource(CoreCommonR.string.mod_icon_nothing)) }
    for ((group, glyphs) in found.groupBy(ModGlyph::group)) {
        wide("group:$group") {
            Text(
                stringResource(glyphGroupTitle(group)), Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        items(glyphs, key = ModGlyph::key, contentType = { "glyph" }) { glyph ->
            ModGlyphTile(glyph, glyph.title(state.chinese), isSelected(glyph)) { onPick(glyph) }
        }
    }
}

private fun glyphGroupTitle(group: String): Int = when (group) {
    "music" -> CoreCommonR.string.mod_icon_group_music
    "app" -> CoreCommonR.string.mod_icon_group_app
    "looks" -> CoreCommonR.string.mod_icon_group_looks
    else -> CoreCommonR.string.mod_icon_group_fun
}

/** 选中的一格换成主题色，图标弹一下 */
@Composable
private fun ModGlyphTile(glyph: ModGlyph, name: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val art = remember(glyph.key) { ModIconArt(ModIconChoice(glyph).icon()) }
    val background by animateColorAsState(if (selected) colors.primary else colors.onSurface.copy(alpha = 0.05f), label = "glyph-back")
    val ink by animateColorAsState(if (selected) colors.onPrimary else colors.onSurface, label = "glyph-ink")
    val scale by animateFloatAsState(if (selected) 1.16f else 1f, NeriMotion.bouncy(), label = "glyph-scale")
    Box(
        Modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(background).selectable(selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            ModIconImage(art, name, Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            }, selected = selected, size = 26.dp)
        }
    }
}

@Composable
internal fun ModIconNote(text: String) = Text(
    text, Modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant
)

/** 读剪贴板里的图标。剪贴板是空的也当作不是图标处理 */
@Composable
internal fun rememberIconPaster(state: ModIconChooserState, onIcon: (SvgIcon) -> Unit): () -> Unit {
    val context = LocalContext.current
    return {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }
        state.read(clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())?.let(onIcon)
    }
}

@Composable
internal fun rememberIconFilePicker(state: ModIconChooserState, onIcon: (SvgIcon) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { state.read(readIconFile(context, uri))?.let(onIcon) }
    }
    // 有的文件管理器不认识 SVG 的类型，会把它变灰选不了，所以不限制类型，读进来再判断
    return { picker.launchOrShowUnavailable(context, arrayOf("*/*")) }
}

private suspend fun readIconFile(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(MAX_FILE_BYTES)
            var read = 0
            while (read < buffer.size) {
                val count = input.read(buffer, read, buffer.size - read)
                if (count < 0) break
                read += count
            }
            String(buffer, 0, read)
        }.orEmpty()
    } catch (_: IOException) {
        ""
    } catch (_: SecurityException) {
        ""
    }
}

/** 比允许的多一点，太大的文件才能说出“太复杂” */
private const val MAX_FILE_BYTES = 80 * 1024
