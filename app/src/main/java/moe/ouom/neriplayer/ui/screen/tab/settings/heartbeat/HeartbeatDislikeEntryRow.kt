package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage

/**
 * 播放设置页「心动模式」卡片的内容：原有静态说明 + 「不喜欢名单」入口行。
 *
 * 为什么整块抽出来而不是在 `SettingsPlaybackSection` 里展开写：
 * 该函数已被行数棘轮顶在基线（439 行）上，任何净增都会让 CI 变红。
 * 整块搬进黑名单自有文件，主函数只留一行调用——既守住棘轮，
 * 又不改动作者卡片容器本身的任何逻辑。
 */
@Composable
internal fun HeartbeatIntroCard() {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_heartbeat_section_title),
        description = stringResource(CoreCommonR.string.settings_heartbeat_section_desc)
    )
    val openSettingsPage = LocalSettingsPageNavigator.current
    if (openSettingsPage != null) {
        HeartbeatDislikeEntryRow(
            title = stringResource(CoreCommonR.string.settings_heartbeat_dislike_title),
            description = stringResource(CoreCommonR.string.settings_heartbeat_dislike_desc),
            onClick = { openSettingsPage(SettingsPage.HeartbeatDislike) }
        )
    }
}

/**
 * 播放设置页里的「不喜欢名单」入口行。
 *
 * 为什么单独写而不是给 `MiuixSettingsSectionIntro` 加参数：那个组件是
 * 多处共用的纯展示卡片，加 `onClick` 会影响其他调用点的语义；
 * 本行只服务这一个入口，独立文件里实现更安全，也不会碰到作者的公共组件。
 *
 * 视觉与设置页其他入口行对齐：左侧标题与说明上下排列，右侧箭头提示可点。
 */
@Composable
internal fun HeartbeatDislikeEntryRow(
    title: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, top = 10.dp, end = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}