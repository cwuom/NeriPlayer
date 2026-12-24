package moe.ouom.neriplayer.ui.screen.artist

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

internal class CreatorWorkTab(val label: String, val icon: ImageVector)

private const val FIXED_TABS = 4

/** 歌手页下面切换歌曲、专辑等内容的标签，内置平台和模组共用 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreatorWorkTabs(tabs: List<CreatorWorkTab>, selected: Int, onSelected: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (NeriDesign.isClean) {
        CleanSegmentedTabs(tabs.map { it.label }, selected, onSelected, modifier.fillMaxWidth().padding(vertical = 8.dp))
        return
    }
    val content: @Composable () -> Unit = {
        tabs.forEachIndexed { index, tab ->
            Tab(
                selected = selected == index,
                onClick = { onSelected(index) },
                text = { Text(tab.label, maxLines = 1) },
                icon = { Icon(tab.icon, contentDescription = null) }
            )
        }
    }
    Surface(modifier.fillMaxWidth().padding(vertical = 8.dp), shape = neriRoundedShape(24.dp), color = Color.Transparent) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.ScreenTopTab,
            modifier = Modifier.fillMaxWidth(),
            shape = neriRoundedShape(24.dp),
            fallbackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
            tintColor = MaterialTheme.colorScheme.surfaceVariant
        ) {
            val colors = MaterialTheme.colorScheme
            if (tabs.size <= FIXED_TABS) PrimaryTabRow(selected, containerColor = Color.Transparent, contentColor = colors.primary, tabs = content)
            else PrimaryScrollableTabRow(
                selected, containerColor = Color.Transparent, contentColor = colors.primary, edgePadding = 8.dp, tabs = content
            )
        }
    }
}
