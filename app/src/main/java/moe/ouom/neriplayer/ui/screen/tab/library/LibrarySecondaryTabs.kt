package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 列表自带 8dp 边距，再补 8dp，标签和搜索框才与页面标题、顶部标签左边对齐 */
internal val LibraryHeaderInset = 8.dp

/**
 * 媒体库内的二级分类（歌单/艺人/专辑等）
 *
 * 与顶部平台标签拉开层级: Material 用一行筛选标签, Clean 顶部已是胶囊行, 这里用分段控件;
 * 左右边距与搜索框一致
 */
@Composable
internal fun LibrarySecondaryTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    MiniPlayerRevealOnPageChange { selectedIndex }
    if (NeriDesign.isClean) {
        CleanSegmentedTabs(
            labels = labels,
            selectedIndex = selectedIndex,
            onSelected = onSelected,
            modifier = modifier.padding(horizontal = LibraryHeaderInset, vertical = 6.dp)
        )
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = LibraryHeaderInset, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        labels.forEachIndexed { index, label ->
            NeriChoiceChip(
                selected = selectedIndex == index,
                onClick = { onSelected(index) },
                label = label
            )
        }
    }
}
