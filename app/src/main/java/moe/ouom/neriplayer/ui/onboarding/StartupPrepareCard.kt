package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.core.download.resource.AutomaticDownloadSpace
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.control.Switch
import moe.ouom.neriplayer.ui.screen.tab.settings.component.download.rememberExistingFavoritesPrompt
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 比停止自动下载的线高一倍，否则刚推荐完下几首就停了 */
private const val RECOMMENDED_FREE_BYTES = 2L * AutomaticDownloadSpace.MINIMUM_FREE_GB shl 30

/**
 * 提前把歌下载好、算好；会用流量和空间，所以只推荐，由用户自己打开
 *
 * 只能放在恢复备份之后：自动下载开着时恢复进来的收藏全算新加入的，几千首会不问就下载
 */
@Composable
internal fun StartupPrepareCard() {
    val repository = rememberAutoSettingSpecRepository()
    val download = AutoSettingsSchema.download.autoDownloadFavoritesEnabled
    val prepare = AutoSettingsSchema.playback.autoPrepareSongsEnabled
    val downloads by remember(repository) { repository.flow(download) }.collectAsState(download.defaultValue)
    val prepares by remember(repository) { repository.flow(prepare) }.collectAsState(prepare.defaultValue)
    val free by produceState<Long?>(null) { value = withContext(Dispatchers.IO) { AutomaticDownloadSpace.freeBytes() } }
    val scope = rememberStorageSafeScope()
    val askAboutExisting = rememberExistingFavoritesPrompt()
    StartupPrepareCard(
        freeBytes = free,
        downloads = downloads,
        prepares = prepares,
        onDownloadsChange = { enabled ->
            scope.launch {
                repository.set(download, enabled)
                askAboutExisting(enabled)
            }
        },
        onPreparesChange = { enabled -> scope.launch { repository.set(prepare, enabled) } }
    )
}

@Composable
internal fun StartupPrepareCard(
    freeBytes: Long?,
    downloads: Boolean,
    prepares: Boolean,
    onDownloadsChange: (Boolean) -> Unit,
    onPreparesChange: (Boolean) -> Unit
) {
    OnboardingGlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(bottom = 6.dp)) {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StartupIconTile(Icons.Rounded.BatteryChargingFull, active = downloads || prepares)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(AppR.string.onboarding_prepare_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    StartupSpaceNote(freeBytes)
                }
            }
            StartupPrepareRow(
                title = stringResource(CoreCommonR.string.settings_auto_download_favorites),
                description = stringResource(CoreCommonR.string.settings_auto_download_favorites_desc),
                checked = downloads,
                onCheckedChange = onDownloadsChange
            )
            StartupPrepareRow(
                title = stringResource(CoreCommonR.string.settings_auto_prepare),
                description = stringResource(AppR.string.onboarding_prepare_auto_desc),
                checked = prepares,
                onCheckedChange = onPreparesChange
            )
        }
    }
}

@Composable
private fun StartupSpaceNote(freeBytes: Long?) {
    val recommended = freeBytes != null && freeBytes >= RECOMMENDED_FREE_BYTES
    val text = when {
        freeBytes == null -> stringResource(AppR.string.onboarding_prepare_desc)
        recommended -> stringResource(AppR.string.onboarding_prepare_space_ample, formatFileSize(freeBytes))
        AutomaticDownloadSpace.isShort(freeBytes) -> stringResource(
            AppR.string.onboarding_prepare_space_low, formatFileSize(freeBytes), AutomaticDownloadSpace.MINIMUM_FREE_GB
        )
        else -> stringResource(AppR.string.onboarding_prepare_desc)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = if (recommended) FontWeight.Medium else null,
        color = if (recommended) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun StartupPrepareRow(title: String, description: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
