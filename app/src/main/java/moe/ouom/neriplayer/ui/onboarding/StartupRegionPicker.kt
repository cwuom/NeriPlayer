package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.common.NeriSegmentedTabs
import moe.ouom.neriplayer.ui.region.contentRegionLabel

private val RegionChoices = listOf(true, false)

/** 先按本机信息选好，不对的话点一下就改；下面的平台顺序会马上跟着变 */
@Composable
internal fun StartupRegionPicker(
    international: Boolean,
    onInternationalChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    OnboardingGlassSurface(
        modifier = modifier.fillMaxWidth().testTag("startupRegionPicker"),
        shape = OnboardingCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(CoreCommonR.string.settings_content_region),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(CoreCommonR.string.settings_content_region_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            NeriSegmentedTabs(
                labels = RegionChoices.map { stringResource(contentRegionLabel(it)) },
                selectedIndex = RegionChoices.indexOf(international),
                onSelected = { onInternationalChange(RegionChoices[it]) },
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}
