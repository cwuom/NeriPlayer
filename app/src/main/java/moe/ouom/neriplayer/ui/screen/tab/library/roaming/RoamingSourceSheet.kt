package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.roaming.LocalRoaming
import moe.ouom.neriplayer.core.roaming.RoamingSourceCoverage
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.SheetTitleInset
import moe.ouom.neriplayer.ui.component.playlist.PlaylistChoiceRow
import moe.ouom.neriplayer.ui.component.playlist.RemotePlaylistChoiceCover
import moe.ouom.neriplayer.ui.component.playlist.prepare.SongPrepareSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverPlaceholder

internal enum class RoamingSheet { SCOPE, PREPARE }

/** 选漫游范围，或者选哪些歌单拿去预处理；后者选完接着打开预处理的面板 */
@Composable
internal fun RoamingSheets(shown: RoamingSheet, choice: RoamingChoice, onChoose: (RoamingChoice) -> Unit, onDismiss: () -> Unit) {
    val coverage by remember { LocalRoaming.library.coverage() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var preparing by remember { mutableStateOf<List<SongItem>?>(null) }
    val songs = preparing
    when {
        songs != null -> SongPrepareSheet(songs, onStarted = onDismiss, onDismissRequest = onDismiss)
        shown == RoamingSheet.SCOPE -> RoamingSourceSheet(
            title = stringResource(CoreCommonR.string.local_roaming_scope),
            confirm = stringResource(CoreCommonR.string.action_done),
            sources = coverage,
            initial = choice.sources,
            allowAll = true,
            onConfirm = { chosen ->
                if (chosen != choice.sources) onChoose(choice.copy(sources = chosen))
                onDismiss()
            },
            onDismiss = onDismiss
        )
        else -> RoamingSourceSheet(
            title = stringResource(CoreCommonR.string.local_roaming_prepare),
            confirm = stringResource(CoreCommonR.string.song_prepare_title),
            sources = coverage.filter { it.remaining.isNotEmpty() },
            initial = choice.sources,
            allowAll = false,
            onConfirm = { chosen ->
                preparing = coverage.filter { it.key in chosen }.flatMap { it.remaining }.distinctBy { it.stableKey() }
            },
            onDismiss = onDismiss
        )
    }
}

/** 勾选歌单的面板，每个歌单写着分析过几首 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoamingSourceSheet(
    title: String,
    confirm: String,
    sources: List<RoamingSourceCoverage>,
    initial: Set<String>,
    allowAll: Boolean,
    onConfirm: (Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface
    ) { RoamingSourcePicker(title, confirm, sources, initial, allowAll, onConfirm) }
}

@Composable
internal fun RoamingSourcePicker(
    title: String,
    confirm: String,
    sources: List<RoamingSourceCoverage>,
    initial: Set<String>,
    allowAll: Boolean,
    onConfirm: (Set<String>) -> Unit
) {
    var chosen by remember { mutableStateOf(initial) }
    // 删掉了的歌单不算选中，否则一个都没勾也能确定
    val existing = chosen.filterTo(LinkedHashSet()) { key -> sources.any { it.key == key } }
    val listState = rememberLazyListState()
    Column {
        SheetHeader(title = title)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f, fill = false).heightIn(max = 520.dp).bottomSheetScrollGuard(),
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            if (allowAll) item(key = "all") {
                PlaylistChoiceRow(
                    name = stringResource(CoreCommonR.string.local_roaming_scope_all),
                    summary = "",
                    modifier = Modifier.toggleable(existing.isEmpty(), role = Role.Checkbox) { chosen = emptySet() },
                    trailing = { Checkbox(checked = existing.isEmpty(), onCheckedChange = null) }
                ) { LibraryCoverPlaceholder(icon = Icons.Outlined.LibraryMusic, size = 48.dp) }
            }
            items(sources, key = { it.key }) { source ->
                val checked = source.key in existing
                PlaylistChoiceRow(
                    name = source.name,
                    summary = stringResource(CoreCommonR.string.local_roaming_analyzed, source.analyzed, source.total),
                    modifier = Modifier.toggleable(checked, role = Role.Checkbox) { on ->
                        chosen = if (on) existing + source.key else existing - source.key
                    },
                    trailing = { Checkbox(checked = checked, onCheckedChange = null) }
                ) { RemotePlaylistChoiceCover(source.cover) }
            }
        }
        HapticButton(
            onClick = { onConfirm(existing) },
            enabled = allowAll || existing.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = SheetTitleInset, vertical = 12.dp)
        ) { Text(confirm) }
    }
}
