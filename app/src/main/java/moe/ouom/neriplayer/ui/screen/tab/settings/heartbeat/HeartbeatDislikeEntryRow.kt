package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage

/**
 * 播放设置页「心动模式」卡片的内容：原有静态说明 + 「不喜欢名单」入口行。
 *
 * 整块放在这里而不是在 `SettingsPlaybackSection` 里展开：那个函数已经顶在行数棘轮的基线上，
 * 主函数只留一行调用。
 */
@Composable
internal fun HeartbeatIntroCard() {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_heartbeat_section_title),
        description = stringResource(CoreCommonR.string.settings_heartbeat_section_desc)
    )
    val openSettingsPage = LocalSettingsPageNavigator.current ?: return
    val countFlow = remember { AppContainer.dislikedSongRepo.entriesFlow.map { it.size } }
    val count by countFlow.collectAsStateWithLifecycle(initialValue = 0)
    HeartbeatDislikeEntryRow(
        title = stringResource(CoreCommonR.string.settings_heartbeat_dislike_title),
        description = stringResource(CoreCommonR.string.settings_heartbeat_dislike_desc),
        count = count,
        onClick = { openSettingsPage(SettingsPage.HeartbeatDislike) }
    )
}

/** 播放设置页里的「不喜欢名单」入口行，右侧带上条目数，进去之前就知道里面有多少。 */
@Composable
internal fun HeartbeatDislikeEntryRow(
    title: String,
    description: String,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, top = 10.dp, end = 10.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusGlyph(
            icon = Icons.Rounded.ThumbDown,
            // Material You 下入口图标用主色容器，与设置页其余强调元素一致
            colors = if (NeriDesign.isClean) DislikeStatus.PERMANENT.colors() else dislikeAccentColors(),
            size = 36.dp,
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (count > 0) {
            Text(
                text = pluralStringResource(R.plurals.heartbeat_dislike_entry_count, count, count),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
