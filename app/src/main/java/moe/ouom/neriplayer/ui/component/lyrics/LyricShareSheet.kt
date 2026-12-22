package moe.ouom.neriplayer.ui.component.lyrics

import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.ExperimentalMaterial3Api
import moe.ouom.neriplayer.ui.component.control.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.cleanTintedAccent
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.util.media.buildRemoteSongShareUrl
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricShareSheet(
    song: SongItem,
    lyrics: List<LyricEntry>,
    initialLine: LyricEntry,
    queue: List<SongItem>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val shareableLyrics = remember(lyrics) {
        lyrics.filter { it.text.isNotBlank() }
    }
    val initialKey = remember(shareableLyrics, initialLine) {
        resolveInitialShareLineKey(shareableLyrics, initialLine)
    }
    val initialIndex = remember(shareableLyrics, initialKey) {
        shareableLyrics.indices
            .firstOrNull { index -> shareLineKey(index, shareableLyrics[index]) == initialKey }
            ?: 0
    }
    val initialScrollIndex = remember(initialIndex) {
        (initialIndex - 2).coerceAtLeast(0)
    }
    val lyricsListState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialScrollIndex
    )
    val shareLineKeys = remember(shareableLyrics) {
        shareableLyrics.mapIndexed { index, line -> shareLineKey(index, line) }
    }
    var selectedKeys by remember(shareableLyrics, initialKey) {
        mutableStateOf(setOfNotNull(initialKey))
    }
    var selectionStartKey by remember(shareableLyrics, initialKey) {
        mutableStateOf(initialKey)
    }
    val selectedLines = remember(shareableLyrics, selectedKeys) {
        shareableLyrics.filterIndexed { index, line ->
            shareLineKey(index, line) in selectedKeys
        }
    }
    val selectedText = remember(selectedLines) {
        selectedLines.joinToString(separator = "\n") { it.text }
    }
    val selectedCharCount = selectedText.length
    val coverUrl = rememberSongDisplayCoverUrl(song)
    var isSharingCard by remember { mutableStateOf(false) }

    LaunchedEffect(shareableLyrics, initialKey) {
        if (shareableLyrics.isEmpty()) {
            onDismiss()
        }
    }
    LaunchedEffect(shareableLyrics, initialScrollIndex) {
        if (shareableLyrics.isNotEmpty()) {
            lyricsListState.scrollToItem(initialScrollIndex)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            LyricShareHeader(
                coverUrl = coverUrl,
                title = stringResource(CoreCommonR.string.lyric_share_selected_lines, selectedLines.size),
                subtitle = stringResource(
                    CoreCommonR.string.lyric_share_character_count,
                    selectedCharCount
                )
            )

            Spacer(Modifier.height(18.dp))

            LazyColumn(
                state = lyricsListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 430.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(
                    items = shareableLyrics,
                    key = { index, line -> shareLineKey(index, line) }
                ) { index, line ->
                    val key = shareLineKeys[index]
                    val selected = key in selectedKeys
                    LyricShareLine(
                        line = line,
                        selected = selected,
                        onToggle = {
                            val previousKeys = selectedKeys
                            val nextKeys = toggleShareLine(
                                currentKeys = previousKeys,
                                toggledKey = key
                            )
                            selectedKeys = nextKeys
                            if (key !in previousKeys) {
                                selectionStartKey = key
                            }
                        },
                        onRangeSelect = {
                            selectedKeys = selectShareLineRange(
                                currentKeys = selectedKeys,
                                lineKeys = shareLineKeys,
                                selectionStartKey = selectionStartKey,
                                targetKey = key
                            )
                        }
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            LyricShareActions(
                enabled = selectedText.isNotBlank(),
                cardInProgress = isSharingCard,
                onCopy = {
                    scope.launch {
                        clipboard.setClipEntry(
                            ClipEntry(ClipData.newPlainText("lyrics", selectedText))
                        )
                        onDismiss()
                    }
                },
                onShareSong = {
                    scope.launch {
                        shareSong(
                            context = context,
                            song = song,
                            queue = queue,
                            onShowMessage = onShowMessage
                        )
                        onDismiss()
                    }
                },
                onShareCard = {
                    if (!isSharingCard) {
                        isSharingCard = true
                        scope.launch {
                            val result = runCatching {
                                createAndShareLyricCard(
                                    context = context,
                                    song = song,
                                    coverUrl = coverUrl,
                                    lyrics = selectedLines,
                                    queue = queue
                                )
                            }.logFailure("LyricShare") { "Create lyric card failed: songId=${song.id}, lines=${selectedLines.size}" }
                            result.onFailure {
                                onShowMessage(
                                    composeResources.getString(CoreCommonR.string.lyric_share_card_failed)
                                )
                            }.onSuccess {
                                onDismiss()
                            }
                            isSharingCard = false
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun LyricShareHeader(
    coverUrl: String?,
    title: String,
    subtitle: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(58.dp),
            shape = neriRoundedShape(12.dp),
            color = if (NeriDesign.isClean) MaterialTheme.colorScheme.surfaceContainerHigh
                else MaterialTheme.colorScheme.surfaceVariant
        ) {
            if (!coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = offlineCachedImageRequest(
                        context = LocalContext.current,
                        data = coverUrl,
                        sizePx = 192,
                        allowHardware = false
                    ),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(58.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .padding(start = 14.dp)
                .weight(1f)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LyricShareLine(
    line: LyricEntry,
    selected: Boolean,
    onToggle: () -> Unit,
    onRangeSelect: () -> Unit
) {
    val shape = neriRoundedShape(14.dp)
    val selectedBrush = Brush.horizontalGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primary.copy(alpha = 0.62f),
            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.48f),
            MaterialTheme.colorScheme.secondary.copy(alpha = 0.42f)
        )
    )
    val background = if (NeriDesign.isClean) {
        Modifier.background(
            if (selected) MaterialTheme.colorScheme.cleanTintedAccent()
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f),
            shape
        )
    } else if (selected) {
        Modifier.background(selectedBrush, shape)
    } else {
        Modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f), shape)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(background)
            .combinedClickable(
                onClick = onToggle,
                onLongClick = onRangeSelect
            )
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Text(
            text = line.text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (selected && NeriDesign.isClean) MaterialTheme.colorScheme.primary
                else if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LyricShareActions(
    enabled: Boolean,
    cardInProgress: Boolean,
    onCopy: () -> Unit,
    onShareSong: () -> Unit,
    onShareCard: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = onCopy,
            enabled = enabled,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                Icons.Outlined.ContentCopy,
                contentDescription = stringResource(CoreCommonR.string.lyric_share_copy_lyrics)
            )
        }
        FilledTonalButton(
            onClick = onShareSong,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                Icons.Outlined.Share,
                contentDescription = stringResource(CoreCommonR.string.lyric_share_song)
            )
        }
        FilledTonalButton(
            onClick = onShareCard,
            enabled = enabled && !cardInProgress,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                Icons.Outlined.Wallpaper,
                contentDescription = stringResource(CoreCommonR.string.lyric_share_card)
            )
        }
    }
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

    val shareUrl = buildRemoteSongShareUrl(song, queue)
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
        putExtra(Intent.EXTRA_TEXT, shareText)
    }
    context.startActivityOrShowUnavailable(Intent.createChooser(sendIntent, null))
}
