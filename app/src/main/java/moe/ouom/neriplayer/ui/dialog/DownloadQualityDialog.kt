package moe.ouom.neriplayer.ui.dialog

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.quality.DownloadQualityPlatform
import moe.ouom.neriplayer.core.download.quality.DownloadQualityQuestions
import moe.ouom.neriplayer.core.download.quality.DownloadQualityRequest
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModSourceLevels
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityPlatform
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 弹窗里的一组档位：一个平台，或者一个模组音源。[platform] 只有内置平台才有 */
internal class DownloadQualityGroup(
    val id: String, val platform: AudioQualityPlatform?, val name: String?, val levels: List<ModLevelOption>, val suggested: String
)

internal fun downloadQualityGroups(request: DownloadQualityRequest): List<DownloadQualityGroup> =
    request.platforms.map { platformGroup(it, request.suggested) } + request.mods.map(::modGroup)

private fun platformGroup(platform: DownloadQualityPlatform, suggested: DownloadAudioQualitySelection) = when (platform) {
    DownloadQualityPlatform.Netease -> platformGroup(platform, AudioQualityPlatform.Netease, suggested.neteaseQuality)
    DownloadQualityPlatform.YouTube -> platformGroup(platform, AudioQualityPlatform.YouTube, suggested.youtubeQuality)
    DownloadQualityPlatform.Bilibili -> platformGroup(platform, AudioQualityPlatform.Bilibili, suggested.biliQuality)
}

private fun platformGroup(platform: DownloadQualityPlatform, shown: AudioQualityPlatform, suggested: String) =
    DownloadQualityGroup(platform.name, shown, null, shown.options.map { ModLevelOption(it.first) }, suggested)

private fun modGroup(mod: ModSourceLevels) = DownloadQualityGroup("mod:${mod.modId}", null, mod.name, mod.options, mod.current)

/** [picked] 是用户在各组里改选的档位，没动过的组就用先选中的那一档 */
internal fun pickedDownloadQuality(request: DownloadQualityRequest, picked: Map<String, String>): DownloadAudioQualitySelection {
    val suggested = request.suggested
    return suggested.copy(
        neteaseQuality = picked[DownloadQualityPlatform.Netease.name] ?: suggested.neteaseQuality,
        youtubeQuality = picked[DownloadQualityPlatform.YouTube.name] ?: suggested.youtubeQuality,
        biliQuality = picked[DownloadQualityPlatform.Bilibili.name] ?: suggested.biliQuality,
        modQualities = suggested.modQualities + request.mods.map(::modGroup).associate { group ->
            group.id.removePrefix("mod:") to (picked[group.id] ?: group.suggested)
        }
    )
}

@Composable
internal fun DownloadQualityDialogHost(request: DownloadQualityRequest?, context: Context) {
    // 流量提醒会让弹窗先收起来，选到一半的内容要留着
    val unfinished = rememberSaveableStateHolder()
    if (request == null) return
    unfinished.SaveableStateProvider(request.id) {
        DownloadQualityDialog(
            request,
            onConfirm = {
                unfinished.removeState(request.id)
                DownloadQualityQuestions.answer(context, request, it)
            },
            onDismiss = {
                unfinished.removeState(request.id)
                DownloadQualityQuestions.dismiss(request)
            }
        )
    }
}

@Composable
internal fun DownloadQualityDialog(
    request: DownloadQualityRequest, onConfirm: (DownloadAudioQualitySelection) -> Unit, onDismiss: () -> Unit
) {
    val groups = remember(request) { downloadQualityGroups(request) }
    var picked by rememberSaveable { mutableStateOf(HashMap<String, String>()) }
    var open by rememberSaveable { mutableStateOf(groups.singleOrNull()?.id) }
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.download_quality_title)) },
        text = {
            ScrollableDialogColumn {
                Text(
                    downloadedSongsLabel(request), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                )
                groups.forEach { group ->
                    val level = picked[group.id] ?: group.suggested
                    if (groups.size > 1) {
                        GroupHeader(group, level, open == group.id) { open = group.id.takeIf { it != open } }
                    }
                    if (open == group.id) {
                        GroupLevels(group, level) { choice ->
                            picked = HashMap(picked).apply { put(group.id, choice) }
                            if (groups.size > 1) open = null
                        }
                    }
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = { onConfirm(pickedDownloadQuality(request, picked)) }) {
                Text(stringResource(CoreCommonR.string.download_quality_confirm))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        }
    )
}

@Composable
private fun downloadedSongsLabel(request: DownloadQualityRequest): String =
    request.songs.singleOrNull()?.displayName()
        ?: pluralStringResource(AppR.plurals.library_song_count, request.songs.size, request.songs.size)

/** 有好几个来源时每个占一行，点开才看到档位，不用翻很长的列表 */
@Composable
private fun GroupHeader(group: DownloadQualityGroup, level: String, open: Boolean, onClick: () -> Unit) = Row(
    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    Icon(groupIcon(group), contentDescription = null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(groupName(group), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(levelTitle(group.levels.first { it.key == level }, group), style = MaterialTheme.typography.bodySmall)
    }
    Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
}

@Composable
private fun GroupLevels(group: DownloadQualityGroup, level: String, onPick: (String) -> Unit) {
    group.levels.forEach { option ->
        MiuixSettingsChoiceRow(
            title = levelTitle(option, group),
            subtitle = option.detail ?: noticeOf(option, group, level),
            selected = option.key == level,
            onClick = { onPick(option.key) }
        )
    }
}

/** 会员和杜比的提醒只跟着选中的那一档，免得每一行都是字 */
@Composable
private fun noticeOf(option: ModLevelOption, group: DownloadQualityGroup, level: String): String? =
    group.platform?.takeIf { option.key == level }?.noticeFor(level)?.let { stringResource(it) }

@Composable
private fun levelTitle(option: ModLevelOption, group: DownloadQualityGroup): String =
    option.title ?: stringResource((group.platform ?: AudioQualityPlatform.Netease).options.first { it.first == option.key }.second)

@Composable
private fun groupIcon(group: DownloadQualityGroup): Painter =
    group.platform?.let { painterResource(it.logo) } ?: rememberVectorPainter(Icons.Rounded.Extension)

@Composable
private fun groupName(group: DownloadQualityGroup): String = when (group.platform) {
    AudioQualityPlatform.Netease -> stringResource(AppR.string.platform_netease)
    AudioQualityPlatform.YouTube -> stringResource(CoreCommonR.string.settings_playback_loudness_offset_youtube_music)
    AudioQualityPlatform.Bilibili -> stringResource(AppR.string.platform_bilibili)
    null -> group.name.orEmpty()
}
