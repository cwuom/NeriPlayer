package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.SheetTitleInset
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard

/** 专辑或歌单的简介：菜单里的一项，点开是底部面板。来源没写简介时两样都不出现 */
internal class CollectionDetails(private val title: String, private val about: RemoteCollectionAbout?, private val opened: MutableState<Boolean>) {
    private val description = about?.description?.trim()?.ifEmpty { null }

    @Composable
    fun MenuItem(close: () -> Unit) {
        if (description != null) DropdownMenuItem(
            text = { Text(stringResource(CoreCommonR.string.action_details)) },
            leadingIcon = { Icon(Icons.Outlined.Info, null) },
            onClick = {
                close()
                opened.value = true
            }
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun Sheet() {
        if (description == null || !opened.value) return
        DensityScaledModalBottomSheet(
            onDismissRequest = { opened.value = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            sheetGesturesEnabled = false, containerColor = MaterialTheme.colorScheme.surface
        ) { CollectionDetailsContent(title, about?.meta.orEmpty().joinToString(" · ") { it.text }, description) }
    }
}

/** [key] 相同视为同一个列表，转屏以后面板还开着 */
@Composable
internal fun rememberCollectionDetails(key: String, title: String, about: RemoteCollectionAbout?): CollectionDetails {
    val opened = rememberSaveable(key) { mutableStateOf(false) }
    return remember(title, about, opened) { CollectionDetails(title, about, opened) }
}

@Composable
internal fun CollectionDetailsContent(title: String, facts: String, description: String) = Column(Modifier.heightIn(max = rememberSheetContentMaxHeight())) {
    val scroll = rememberScrollState()
    SheetHeader(title, subtitle = facts)
    SelectionContainer(
        Modifier.weight(1f, fill = false).fillMaxWidth()
            .sheetEdgeFade(MaterialTheme.colorScheme.surface, hiddenAbove = { scroll.value }, hiddenBelow = { scroll.maxValue - scroll.value })
            .bottomSheetScrollGuard().verticalScroll(scroll)
    ) {
        Text(
            description, Modifier.padding(start = SheetTitleInset, end = SheetTitleInset, bottom = 24.dp),
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface
        )
    }
}
