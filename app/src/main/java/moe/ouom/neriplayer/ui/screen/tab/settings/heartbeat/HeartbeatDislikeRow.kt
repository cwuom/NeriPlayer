package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

/**
 * 「不喜欢名单」的一行。
 *
 * 布局照搬媒体库歌单页的歌单行：左侧勾选框（多选模式）与封面，
 * 封面右侧是歌名与副标题上下堆叠的 Column，右侧横向排布
 * 「时长 / 策略标签 / 三点菜单」。
 *
 * 为什么不让这里直接吃 `SongItem`：名单只存身份键，歌名封面是运行时解析出来的，
 * 行组件只认解析结果，既便于预览也避免把曲库类型泄漏到设置页。
 */
@Composable
internal fun HeartbeatDislikeRow(
    item: DislikeListItem,
    durationText: String?,
    selectionMode: Boolean,
    selected: Boolean,
    nowMs: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSelection: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val isArtist = item.entry.kind == DislikeKind.ARTIST
    val rowBackground = if (selectionMode && selected) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBackground)
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelection() else onClick() },
                onLongClick = onLongClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(checked = selected, onCheckedChange = { onToggleSelection() })
        }
        DislikeRowThumbnail(item = item, isArtist = isArtist)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!isArtist && durationText != null) {
                Text(
                    text = durationText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val label = policyLabelOf(item.entry, nowMs, currentPolicyLabelStrings())
            if (label.isNotEmpty()) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            IconButton(onClick = onOpenDetail, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 把静态资源转成纯逻辑用的文案包。
 *
 * 放在 UI 层而不是 [DislikePolicyLabel.kt]：那个文件要保持无 Compose 依赖，
 * 测试才能当普通 JUnit 跑。
 */
@Composable
internal fun currentPolicyLabelStrings(): PolicyLabelStrings = PolicyLabelStrings(
    permanent = stringResource(R.string.heartbeat_dislike_label_permanent),
    suppressFormat = stringResource(R.string.heartbeat_dislike_label_suppress),
    blockFormat = stringResource(R.string.heartbeat_dislike_label_block),
    separator = stringResource(R.string.heartbeat_dislike_label_separator),
)

/**
 * 行左侧的图标位。
 *
 * 歌手条目没有封面，用固定的人形图标占位；歌曲条目正常显示专辑封面，
 * 拿不到封面时退回音符图标——空着一块会让列表看起来像没加载完。
 */
@Composable
private fun DislikeRowThumbnail(item: DislikeListItem, isArtist: Boolean) {
    val shape = RoundedCornerShape(8.dp)
    val size = 44.dp
    if (isArtist || item.coverUrl.isNullOrBlank()) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isArtist) Icons.Outlined.Person else Icons.Outlined.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        return
    }
    AsyncImage(
        model = item.coverUrl,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
}