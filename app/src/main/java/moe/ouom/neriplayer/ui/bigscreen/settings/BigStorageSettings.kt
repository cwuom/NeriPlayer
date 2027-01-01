package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.units.GIBIBYTE_BYTES
import moe.ouom.neriplayer.common.units.MEBIBYTE_BYTES
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.download.network.MAX_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.data.model.storage.StorageCacheClearOptions
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.ksp.annotations.AutoSettingSpec
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityPlatform
import moe.ouom.neriplayer.ui.settings.route.rememberAppSettingsCacheClearOwner

private val CacheLimits = listOf(0L, 512 * MEBIBYTE_BYTES) + listOf(1, 2, 5, 10).map { it * GIBIBYTE_BYTES } + CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES

@Composable
internal fun BigStorageRows() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val limit by repo.maxCacheSizeBytesFlow.collectAsStateWithLifecycle(initialValue = CacheSizePolicy.DEFAULT_CACHE_SIZE_BYTES)
    BigChoiceRow(
        title = stringResource(CoreCommonR.string.settings_cache_limit),
        options = CacheLimits.map { BigChoice(it, cacheSizeLabel(it)) },
        current = limit,
        focusKey = "cache_limit",
        value = cacheSizeLabel(limit),
        onSelect = { screen.scope.launch { repo.setMaxCacheSizeBytes(it) } }
    )
    BigClearCacheRow()
    BigSpecSwitch(AutoSettingsSchema.download.autoDownloadFavoritesEnabled)
    BigDownloadQualityRows()
    BigSpecChoice(AutoSettingsSchema.download.downloadParallelism, (1..MAX_DOWNLOAD_PARALLELISM).map { BigChoice(it, it.toString()) })
    BigSpecSwitch(AutoSettingsSchema.download.downloadMetadataPostProcessingEnabled)
}

/** 下载前会问音质时，下面几项都用不上；下载音质不跟着播放走的时候，才分平台来选 */
@Composable
private fun BigDownloadQualityRows() {
    val repo = AppContainer.settingsRepo
    val schema = AutoSettingsSchema.download
    val asks by remember(repo) { repo.settingFlow(schema.downloadAskAudioQuality) }.collectAsStateWithLifecycle(initialValue = false)
    BigSpecSwitch(schema.downloadAskAudioQuality)
    if (asks) return
    val follow by remember(repo) { repo.settingFlow(schema.downloadFollowPlaybackAudioQuality) }.collectAsStateWithLifecycle(initialValue = true)
    BigSpecSwitch(schema.downloadFollowPlaybackAudioQuality)
    if (follow) return
    val youTube by repo.youtubeEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    BigDownloadQualityRow(schema.downloadNeteaseAudioQuality, AudioQualityPlatform.Netease)
    BigDownloadQualityRow(schema.downloadBiliAudioQuality, AudioQualityPlatform.Bilibili)
    if (youTube) BigDownloadQualityRow(schema.downloadYouTubeAudioQuality, AudioQualityPlatform.YouTube)
}

@Composable
private fun BigDownloadQualityRow(setting: AutoSettingSpec<String>, platform: AudioQualityPlatform) =
    BigSpecChoice(setting, platform.options.map { (key, label) -> BigChoice(key, stringResource(label)) })

@Composable
private fun cacheSizeLabel(bytes: Long): String = when {
    bytes == CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES -> stringResource(CoreCommonR.string.settings_cache_unlimited)
    bytes >= GIBIBYTE_BYTES -> stringResource(CoreCommonR.string.settings_cache_size_gb, bytes.toFloat() / GIBIBYTE_BYTES)
    else -> stringResource(CoreCommonR.string.settings_cache_size_mb, (bytes / MEBIBYTE_BYTES).toInt())
}

@Composable
private fun BigClearCacheRow() {
    val screen = LocalBigScreen.current
    val owner = rememberAppSettingsCacheClearOwner(AppContainer.applicationContext)
    var clearing by remember { mutableStateOf(false) }
    val title = stringResource(CoreCommonR.string.settings_clear_cache)
    BigOptionRow(
        title = title,
        summary = stringResource(CoreCommonR.string.settings_clear_cache_desc),
        enabled = !clearing,
        focusKey = "clear_cache",
        onClick = {
            screen.panels.show(title) {
                BigConfirm(
                    stringResource(CoreCommonR.string.settings_clear_cache_warning),
                    stringResource(CoreCommonR.string.action_confirm_clear), screen.panels, Icons.Rounded.DeleteSweep
                ) {
                    clearing = true
                    screen.scope.launch {
                        val message = try {
                            owner.clear(StorageCacheClearOptions())
                        } finally {
                            clearing = false
                        }
                        screen.tell(message)
                    }
                }
            }
        }
    )
}

@Composable
internal fun BigConfirm(message: String, confirm: String, panels: BigPanelState, icon: ImageVector, onConfirm: () -> Unit) =
    BigConfirm(message, confirm, onCancel = panels::close, icon = icon) {
        panels.close()
        onConfirm()
    }

/** 面板里的二次确认；焦点先停在取消上，连按确定键不会误删 */
@Composable
internal fun BigConfirm(message: String, confirm: String, onCancel: () -> Unit, icon: ImageVector, onConfirm: () -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            message, style = BigText.body, color = LocalContentColor.current.copy(alpha = 0.8f),
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp)
        )
        BigOptionRow(stringResource(CoreCommonR.string.action_cancel), icon = Icons.Rounded.Close, onClick = onCancel)
        BigOptionRow(confirm, icon = icon, onClick = onConfirm)
    }
