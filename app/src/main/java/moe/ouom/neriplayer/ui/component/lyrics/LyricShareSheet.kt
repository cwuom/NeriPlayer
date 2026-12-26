package moe.ouom.neriplayer.ui.component.lyrics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.source.songShareUrl
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.lyrics.parser.hasWordTimedEntries
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices
import moe.ouom.neriplayer.ui.component.lyrics.card.LyricCardContent
import moe.ouom.neriplayer.ui.component.lyrics.card.LyricCardDesigner
import moe.ouom.neriplayer.ui.component.lyrics.card.LyricCardLine
import moe.ouom.neriplayer.ui.component.lyrics.card.shareLyricCard
import moe.ouom.neriplayer.ui.component.control.FilterChip
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.DialogButtonHeight
import moe.ouom.neriplayer.ui.component.overlay.FilledDialogActionButton
import moe.ouom.neriplayer.ui.component.overlay.SheetActionBar
import moe.ouom.neriplayer.ui.component.overlay.SheetCardInset
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.SheetRowInset
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods

private val LineListMaxHeight = 430.dp
private val LineCorner = 14.dp
private val TwoPaneWindowHeight = 520.dp
private const val DesignerHeightFraction = 0.84f
private const val UnselectedLineAlpha = 0.55f
private const val SelectedLineTint = 0.12f

/**
 * 分享歌词分两步：先选要分享的几句，再决定是复制、分享歌曲，还是做成图片。
 * [translatedLyrics] 按时间对到每一句；[cardStyle] 是上次用的图片样式，带不带翻译也记在里面，
 * 复制文字和做图片都照它来。页面里用 [SavedStyleLyricShareSheet]，它会把样式存进设置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricShareSheet(
    song: SongItem,
    lyrics: List<LyricEntry>,
    initialLine: LyricEntry,
    queue: List<SongItem>,
    cardStyle: LyricCardStyle,
    onCardStyleChange: (LyricCardStyle) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    translatedLyrics: List<LyricEntry> = emptyList(),
    onShowMessage: (String) -> Unit = {},
    exportLyrics: List<LyricEntry> = lyrics,
    lyricOffsetMs: Long = 0L,
    lrcExporter: LyricLrcExporter? = null
) {
    val context = LocalContext.current
    val mods = LocalSongMenuMods.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val lines = remember(lyrics, translatedLyrics) { shareableLines(lyrics, translatedLyrics) }
    val initialKey = remember(lines, initialLine) { resolveInitialShareLineKey(lines.map { it.entry }, initialLine) }
    var selectedKeys by remember(lines, initialKey) { mutableStateOf(setOfNotNull(initialKey)) }
    val selectedLines = remember(lines, selectedKeys) { lines.filter { it.key in selectedKeys } }
    var style by remember { mutableStateOf(cardStyle) }
    val changeStyle = { next: LyricCardStyle ->
        style = next
        onCardStyleChange(next)
    }
    var designing by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(lines) {
        if (lines.isEmpty()) onDismiss()
    }

    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        AnimatedContent(
            targetState = designing,
            transitionSpec = { fadeIn() togetherWith fadeOut() using SizeTransform(clip = false) },
            label = "lyric_share_step"
        ) { makingCard ->
            if (makingCard) {
                val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
                LyricCardDesigner(
                    content = remember(song, selectedLines) {
                        LyricCardContent(
                            title = song.displayName(),
                            artist = song.displayArtist(),
                            lines = selectedLines.map { LyricCardLine(it.entry.text.trim(), it.translation) }
                        )
                    },
                    coverUrl = rememberSongDisplayCoverUrl(song),
                    initialStyle = style,
                    maxHeight = windowHeight * DesignerHeightFraction,
                    twoPane = windowHeight < TwoPaneWindowHeight,
                    onStyleChange = changeStyle,
                    onShare = { card ->
                        shareLyricCard(context, card, song, queue, mods)
                        onDismiss()
                    },
                    onBack = { designing = false }
                )
            } else {
                ChooseLines(
                    lines = lines,
                    selectedKeys = selectedKeys,
                    initialKey = initialKey,
                    withTranslation = style.showTranslation,
                    onTranslationChange = { changeStyle(style.copy(showTranslation = it)) },
                    onSelectionChange = { selectedKeys = it },
                    exportAction = {
                        if (exportLyrics.hasWordTimedEntries()) {
                            LyricLrcExportButton(
                                exporter = lrcExporter ?: rememberLyricLrcExporter(onShowMessage),
                                song = song,
                                lyrics = exportLyrics,
                                offsetMs = lyricOffsetMs,
                                onSuccess = onDismiss
                            )
                        }
                    },
                    actions = {
                        ShareActions(
                            text = shareText(selectedLines, style.showTranslation),
                            onShareSong = { shareSong(context, song, queue, mods, onShowMessage) },
                            onMakeCard = { designing = true },
                            onDismiss = onDismiss
                        )
                    }
                )
            }
        }
    }
}

private class ShareableLine(val key: String, val entry: LyricEntry, val translation: String?)

private fun shareText(lines: List<ShareableLine>, withTranslation: Boolean): String = lines.joinToString("\n") {
    listOfNotNull(it.entry.text, it.translation.takeIf { withTranslation }).joinToString("\n")
}

private fun shareableLines(lyrics: List<LyricEntry>, translatedLyrics: List<LyricEntry>): List<ShareableLine> {
    val shown = lyrics.filter { it.text.isNotBlank() }
    val matched = matchTranslationsToLineIndices(shown, translatedLyrics)
    return shown.mapIndexed { index, line ->
        val translation = resolveLyricTranslationText(line, matched[index], showEmbeddedTranslations = true)
        ShareableLine(shareLineKey(index, line), line, translation?.trim()?.takeIf { it.isNotEmpty() && it != line.text.trim() })
    }
}

@Composable
private fun ChooseLines(
    lines: List<ShareableLine>,
    selectedKeys: Set<String>,
    initialKey: String?,
    withTranslation: Boolean,
    onTranslationChange: (Boolean) -> Unit,
    onSelectionChange: (Set<String>) -> Unit,
    exportAction: @Composable () -> Unit,
    actions: @Composable () -> Unit
) {
    val firstShown = remember(lines, initialKey) { (lines.indexOfFirst { it.key == initialKey } - 2).coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = firstShown)
    val lineKeys = remember(lines) { lines.map { it.key } }
    var rangeStart by remember(lines, initialKey) { mutableStateOf(initialKey) }
    val characters = remember(lines, selectedKeys, withTranslation) {
        shareText(lines.filter { it.key in selectedKeys }, withTranslation).length
    }
    val hasTranslation = remember(lines) { lines.any { it.translation != null } }
    LaunchedEffect(lines, firstShown) {
        if (lines.isNotEmpty()) listState.scrollToItem(firstShown)
    }

    Column {
        SheetHeader(
            title = stringResource(CoreCommonR.string.lyric_share_selected_lines, selectedKeys.size),
            subtitle = stringResource(CoreCommonR.string.lyric_share_character_count, characters) + " · " +
                stringResource(CoreCommonR.string.lyric_share_range_hint),
            trailing = {
                if (hasTranslation) TranslationToggle(withTranslation, onTranslationChange)
                exportAction()
            }
        )
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = LineListMaxHeight)
                .listEdgeFade(listState)
                .bottomSheetScrollGuard()
        ) {
            itemsIndexed(lines, key = { _, line -> line.key }) { index, line ->
                LyricShareLine(
                    line = line,
                    withTranslation = withTranslation,
                    selected = line.key in selectedKeys,
                    joinsAbove = lineKeys.getOrNull(index - 1) in selectedKeys,
                    joinsBelow = lineKeys.getOrNull(index + 1) in selectedKeys,
                    onToggle = {
                        if (line.key !in selectedKeys) rangeStart = line.key
                        onSelectionChange(toggleShareLine(selectedKeys, line.key))
                    },
                    onRangeSelect = {
                        onSelectionChange(selectShareLineRange(selectedKeys, lineKeys, rangeStart, line.key))
                    }
                )
            }
        }
        actions()
    }
}

/** 放在标题右边：要不要带翻译，列表、复制的文字和图片一起变。 */
@Composable
private fun TranslationToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    FilterChip(
        selected = checked,
        onClick = { onCheckedChange(!checked) },
        label = { Text(stringResource(CoreCommonR.string.lyric_share_with_translation)) },
        modifier = Modifier.padding(end = 8.dp),
        leadingIcon = { Icon(if (checked) Icons.Rounded.Check else Icons.Outlined.Translate, null, Modifier.size(16.dp)) }
    )
}

@Composable
private fun Modifier.listEdgeFade(state: LazyListState): Modifier = sheetEdgeFade(
    color = MaterialTheme.colorScheme.surface,
    hiddenAbove = { if (state.canScrollBackward) Int.MAX_VALUE else 0 },
    hiddenBelow = { if (state.canScrollForward) Int.MAX_VALUE else 0 }
)

/** 相邻的选中行连成一整块，一眼看出要分享哪一段。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LyricShareLine(
    line: ShareableLine,
    withTranslation: Boolean,
    selected: Boolean,
    joinsAbove: Boolean,
    joinsBelow: Boolean,
    onToggle: () -> Unit,
    onRangeSelect: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val top by animateDpAsState(if (selected && joinsAbove) 0.dp else LineCorner, label = "lyric_share_line_top")
    val bottom by animateDpAsState(if (selected && joinsBelow) 0.dp else LineCorner, label = "lyric_share_line_bottom")
    val tint by animateColorAsState(
        colors.primary.copy(alpha = if (selected) SelectedLineTint else 0f), label = "lyric_share_line_tint"
    )
    val ink by animateColorAsState(
        colors.onSurface.copy(alpha = if (selected) 1f else UnselectedLineAlpha), label = "lyric_share_line_ink"
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SheetCardInset)
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .background(tint)
            .combinedClickable(role = Role.Checkbox, onClick = onToggle, onLongClick = onRangeSelect)
            .semantics { this.selected = selected }
            .padding(horizontal = SheetRowInset, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = line.entry.text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = ink
        )
        if (withTranslation && line.translation != null) {
            Text(
                text = line.translation,
                style = MaterialTheme.typography.bodyMedium,
                color = ink.copy(alpha = ink.alpha * 0.72f)
            )
        }
    }
}

@Composable
private fun ShareActions(
    text: String,
    onShareSong: suspend () -> Unit,
    onMakeCard: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    SheetActionBar {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundAction(Icons.Outlined.ContentCopy, stringResource(CoreCommonR.string.lyric_share_copy_lyrics)) {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("lyrics", text)))
                    onDismiss()
                }
            }
            RoundAction(Icons.Outlined.Share, stringResource(CoreCommonR.string.lyric_share_song)) {
                scope.launch {
                    onShareSong()
                    onDismiss()
                }
            }
            FilledDialogActionButton(
                onClick = onMakeCard,
                modifier = Modifier.weight(1f).heightIn(min = DialogButtonHeight),
                enabled = text.isNotBlank()
            ) {
                Icon(Icons.Outlined.Image, contentDescription = null, Modifier.size(20.dp))
                Text(stringResource(CoreCommonR.string.lyric_card_make), Modifier.padding(start = 8.dp), maxLines = 1)
            }
        }
    }
}

@Composable
private fun RoundAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(DialogButtonHeight)
            .clip(CircleShape)
            .background(colors.onSurface.copy(alpha = 0.07f))
            .combinedClickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, description, tint = colors.onSurface) }
}

internal fun toggleShareLine(
    currentKeys: Set<String>,
    toggledKey: String
): Set<String> {
    if (toggledKey in currentKeys) {
        return if (currentKeys.size > 1) currentKeys - toggledKey else currentKeys
    }
    return currentKeys + toggledKey
}

internal fun selectShareLineRange(
    currentKeys: Set<String>,
    lineKeys: List<String>,
    selectionStartKey: String?,
    targetKey: String
): Set<String> {
    val targetIndex = lineKeys.indexOf(targetKey)
    if (targetIndex < 0) return currentKeys

    val selectionStartIndex = lineKeys.indexOf(selectionStartKey)
    if (selectionStartIndex < 0) return currentKeys + targetKey

    val rangeStart = minOf(selectionStartIndex, targetIndex)
    val rangeEnd = maxOf(selectionStartIndex, targetIndex)
    return currentKeys + lineKeys.subList(rangeStart, rangeEnd + 1)
}

private fun resolveInitialShareLineKey(
    lyrics: List<LyricEntry>,
    initialLine: LyricEntry
): String? {
    if (lyrics.isEmpty()) return null
    val exactIndex = lyrics.indexOfFirst { line ->
        line.startTimeMs == initialLine.startTimeMs &&
            line.text == initialLine.text
    }
    if (exactIndex >= 0) {
        return shareLineKey(exactIndex, lyrics[exactIndex])
    }

    val nearest = lyrics
        .mapIndexed { index, line -> index to kotlin.math.abs(line.startTimeMs - initialLine.startTimeMs) }
        .minByOrNull { it.second }
        ?.first
        ?: return shareLineKey(0, lyrics.first())
    return shareLineKey(nearest, lyrics[nearest])
}

private fun shareLineKey(index: Int, line: LyricEntry): String {
    return "$index:${line.startTimeMs}:${line.endTimeMs}:${line.text}"
}

private suspend fun shareSong(
    context: Context,
    song: SongItem,
    queue: List<SongItem>,
    mods: AppMods?,
    onShowMessage: (String) -> Unit
) {
    if (song.isLocalSong()) {
        val shared = runCatching {
            LocalMediaSupport.shareSongFile(context, song)
        }.logFailure("LyricShare") { "Share local song failed: songId=${song.id}" }.getOrElse { false }
        if (!shared) {
            onShowMessage(context.getString(CoreCommonR.string.local_song_share_failed))
        }
        return
    }

    val shareUrl = songShareUrl(song, queue, mods)
    val shareText = if (shareUrl.isNullOrBlank()) {
        "${song.displayName()} - ${song.displayArtist()}"
    } else {
        context.getString(
            CoreCommonR.string.nowplaying_share_song,
            song.displayName(),
            song.displayArtist(),
            shareUrl,
        )
    }
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, mods?.playback?.sharedText(song, shareText, shareUrl) ?: shareText)
    }
    context.startActivityOrShowUnavailable(Intent.createChooser(sendIntent, null))
}
