package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component/AudioQualityRows
 * Updated: 2026/3/23
 */

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.datastore.preferences.core.Preferences
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

private const val BILI_DOLBY_QUALITY = "dolby"

private val NeteaseMemberQualities = setOf("lossless", "hires", "jyeffect", "sky", "jymaster")

internal enum class AudioQualityPlatform(@param:DrawableRes val logo: Int, val options: List<Pair<String, Int>>) {
    Netease(
        CoreCommonR.drawable.ic_netease_cloud_music,
        listOf(
            "standard" to CoreCommonR.string.quality_standard,
            "higher" to CoreCommonR.string.quality_high,
            "exhigh" to CoreCommonR.string.quality_very_high,
            "lossless" to CoreCommonR.string.quality_lossless,
            "hires" to CoreCommonR.string.quality_hires,
            "jyeffect" to CoreCommonR.string.quality_hd_surround,
            "sky" to CoreCommonR.string.quality_surround,
            "jymaster" to CoreCommonR.string.settings_audio_quality_jymaster
        )
    ),
    YouTube(
        CoreCommonR.drawable.ic_youtube,
        listOf(
            "low" to CoreCommonR.string.settings_audio_quality_standard,
            "medium" to CoreCommonR.string.settings_audio_quality_medium,
            "high" to CoreCommonR.string.settings_audio_quality_high,
            "very_high" to CoreCommonR.string.quality_very_high
        )
    ),
    Bilibili(
        CoreCommonR.drawable.ic_bilibili,
        listOf(
            BILI_DOLBY_QUALITY to CoreCommonR.string.settings_dolby,
            "hires" to CoreCommonR.string.quality_hires,
            "lossless" to CoreCommonR.string.quality_lossless,
            "high" to CoreCommonR.string.settings_audio_quality_high,
            "medium" to CoreCommonR.string.settings_audio_quality_medium,
            "low" to CoreCommonR.string.settings_audio_quality_low
        )
    );

    /** 刚选中的档位需要会员或特定设备时要说明的话。 */
    fun noticeFor(quality: String): Int? = when {
        this == Netease && quality in NeteaseMemberQualities ->
            CoreCommonR.string.settings_audio_quality_netease_member_quality_notice
        this == Bilibili && quality == BILI_DOLBY_QUALITY ->
            CoreCommonR.string.settings_audio_quality_bili_dolby_notice
        else -> null
    }
}

internal class AudioQualityChoice(
    val platform: AudioQualityPlatform,
    val key: Preferences.Key<String>,
    val value: String,
    val label: String,
    val onChange: (String) -> Unit
)

/** One row per platform; each opens its own list of levels. */
@Composable
internal fun AudioQualityRows(vararg platforms: AudioQualityChoice, international: Boolean = false) {
    val choices = if (international) {
        platforms.sortedByDescending { it.platform == AudioQualityPlatform.YouTube }
    } else platforms.toList()
    var editing by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxWidth()) {
        choices.forEach { choice ->
            SettingChoiceRow(
                key = choice.key,
                value = choice.label,
                icon = painterResource(choice.platform.logo),
                onClick = { editing = choice.key.name }
            )
        }
    }
    choices.firstOrNull { it.key.name == editing }?.let { choice ->
        QualityOptionsDialog(
            title = stringResource(AutoSettingsMetadata.requireSetting(choice.key).titleRes),
            selectedValue = choice.value,
            options = choice.platform.options.map { (level, label) -> level to stringResource(label) },
            onDismiss = { editing = null },
            onSelect = { level ->
                editing = null
                choice.onChange(level)
                if (level != choice.value) notice = choice.platform.noticeFor(level)
            }
        )
    }
    notice?.let { message -> AudioQualityNoticeDialog(message, onDismiss = { notice = null }) }
}

@Composable
internal fun QualityOptionsDialog(
    title: String,
    selectedValue: String,
    options: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    details: Map<String, String?> = emptyMap(),
    onSelect: (String) -> Unit
) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            ScrollableDialogColumn {
                options.forEach { (level, label) ->
                    MiuixSettingsChoiceRow(
                        title = label,
                        subtitle = details[level],
                        selected = level == selectedValue,
                        onClick = { onSelect(level) }
                    )
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_close))
            }
        }
    )
}

@Composable
private fun AudioQualityNoticeDialog(
    messageRes: Int,
    onDismiss: () -> Unit
) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.dialog_hint)) },
        text = {
            DialogMessage(stringResource(messageRes))
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_confirm))
            }
        }
    )
}
