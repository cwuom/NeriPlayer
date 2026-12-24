package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.text.format.Formatter
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FontDownload
import androidx.compose.material.icons.outlined.Gradient
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.editor.severityTint
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileEntry

private val icons: Map<String, ImageVector> = listOf(
    "js" to Icons.Outlined.Code,
    "json xml csv" to Icons.Outlined.DataObject,
    "agsl glsl" to Icons.Outlined.Gradient,
    "html css" to Icons.Outlined.Language,
    "png jpg jpeg webp gif avif svg" to Icons.Outlined.Image,
    "mp3 ogg opus m4a aac wav flac" to Icons.Outlined.AudioFile,
    "ttf otf" to Icons.Outlined.FontDownload
).flatMap { (kinds, icon) -> kinds.split(' ').map { it to icon } }.toMap()

internal fun fileIcon(path: String): ImageVector =
    if (path.startsWith(PackPaths.WORDS)) Icons.Outlined.Translate else icons[PackPaths.extension(path)] ?: Icons.Outlined.Description

@Composable
internal fun fileSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

/** 一个文件现在的样子。[problems] 是有几个问题和最严重的那种，[isNarrow] 时不写大小，地方留给名字 */
internal class ModFileLook(
    val isOpen: Boolean = false, val isChanged: Boolean = false, val problems: Pair<Int, ScriptProblemKind.Severity>? = null, val isNarrow: Boolean = false
)

/** 列表里的一个文件。编辑器和模组的详情页都用它，[trailing] 放在最右边 */
@Composable
internal fun ModFileLine(
    entry: ModFileEntry, look: ModFileLook, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {}
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (look.isOpen) colors.secondaryContainer else Color.Transparent, NeriMotion.smooth(), label = "file")
    val tint = if (look.isOpen) colors.onSecondaryContainer else colors.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(14.dp)).background(background)
            .semantics { selected = look.isOpen }
            .combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = {
                context.performHapticFeedback()
                onClick()
            })
            .heightIn(min = 48.dp).padding(start = (if (entry.folder.isEmpty()) 12 else 24).dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(fileIcon(entry.path), contentDescription = null, Modifier.size(20.dp), tint = tint)
        Text(
            entry.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis, color = if (look.isOpen) colors.onSecondaryContainer else colors.onSurface
        )
        ModFileMarks(look)
        if (!look.isNarrow) Text(fileSize(entry.size), style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
        trailing()
    }
}

/** 没保存的圆点和问题的个数 */
@Composable
internal fun ModFileMarks(look: ModFileLook) {
    look.problems?.let { (count, severity) ->
        val spoken = stringResource(CoreCommonR.string.mod_file_problems, count)
        Text(
            count.toString(), Modifier.semantics { contentDescription = spoken }, style = MaterialTheme.typography.labelMedium, color = severityTint(severity)
        )
    }
    if (look.isChanged) {
        val spoken = stringResource(CoreCommonR.string.mod_editor_unsaved)
        Box(Modifier.semantics { contentDescription = spoken }.size(7.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
    }
}

@Composable
internal fun ModFolderLine(row: ModFileRow.Folder, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (row.isOpen) 90f else 0f, NeriMotion.snappy(), label = "folder")
    val colors = MaterialTheme.colorScheme
    val state = stringResource(if (row.isOpen) CoreCommonR.string.mod_folder_open else CoreCommonR.string.mod_folder_closed)
    Row(
        modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(14.dp)).combinedClickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = state }.heightIn(min = 40.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, Modifier.size(18.dp).graphicsLayer { rotationZ = turn },
            tint = colors.onSurfaceVariant
        )
        Text(
            row.path, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, maxLines = 1,
            overflow = TextOverflow.StartEllipsis
        )
        Text(row.count.toString(), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant.copy(alpha = 0.7f))
    }
}

/** 文件夹收起、文件增减时，别的行让开的动作 */
internal fun LazyItemScope.fileRowMotion(): Modifier = Modifier.animateItem(NeriMotion.smooth(), NeriMotion.smooth(), NeriMotion.smooth())
