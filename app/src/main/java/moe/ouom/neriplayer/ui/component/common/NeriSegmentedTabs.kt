package moe.ouom.neriplayer.ui.component.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** A few equal choices in one row: M3 segmented buttons, or the clean sliding capsule. */
@Composable
internal fun NeriSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (labels.isEmpty()) return
    val current = selectedIndex.coerceIn(labels.indices)
    if (NeriDesign.isClean) {
        CleanSegmentedTabs(
            labels = labels,
            selectedIndex = current,
            onSelected = onSelected,
            modifier = modifier,
            maxFixedItems = labels.size
        )
        return
    }
    val context = LocalContext.current
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(
                selected = index == current,
                onClick = {
                    if (index != current) {
                        context.performHapticFeedback()
                        onSelected(index)
                    }
                },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = labels.size),
                icon = {}
            ) {
                Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
