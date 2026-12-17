package moe.ouom.neriplayer.ui.screen.tab.settings.about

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.about/SettingsAboutSection
 * Updated: 2026/11/29
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.update.AppUpdateManager
import moe.ouom.neriplayer.core.update.offeredVersion
import moe.ouom.neriplayer.core.update.download.InstalledApkInspector
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.appicon.rememberAppIconSelection
import moe.ouom.neriplayer.ui.screen.tab.settings.about.icon.AppIconSheet
import moe.ouom.neriplayer.ui.screen.tab.settings.about.icon.titleRes
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.miuixSettingsSectionCardItem
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateChip
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateTone
import moe.ouom.neriplayer.ui.screen.tab.settings.update.appUpdateStatusPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.update.labelRes
import moe.ouom.neriplayer.ui.settings.SettingRowIcon
import moe.ouom.neriplayer.util.format.convertTimestampToDate

internal object NeriPlayerLinks {
    const val REPOSITORY = "https://github.com/cwuom/NeriPlayer"
    const val RELEASES = "$REPOSITORY/releases"
    const val ISSUES = "$REPOSITORY/issues"
    const val LICENSE = "$REPOSITORY/blob/master/LICENSE"
    const val THIRD_PARTY_LICENSES = "$REPOSITORY/blob/master/THIRD_PARTY_LICENSES.md"
}

internal class SettingsAboutHighlight(
    val targetId: String?,
    val pulse: Int,
    val onFinished: (() -> Unit)?
)

internal fun LazyListScope.settingsAboutPageItems(
    devModeEnabled: Boolean,
    onDevModeChange: (Boolean) -> Unit,
    onInlineMessageChange: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    highlight: SettingsAboutHighlight
) {
    item(key = "About:hero") {
        val context = LocalContext.current
        val abis by produceState<String?>(null, context) {
            value = withContext(Dispatchers.IO) {
                context.applicationInfo.sourceDir?.let { InstalledApkInspector.nativeAbis(File(it)) }
                    ?.sorted()?.joinToString(" · ")?.ifBlank { null }
            }
        }
        SettingsAboutHero(installedAbis = abis)
    }
    miuixSettingsSectionCardItem("About:update") {
        SettingsAboutIconEntry(highlight)
        SettingsAboutUpdateEntry()
    }
    item(key = "About:build-title") { MiuixSettingsSectionIntro(stringResource(R.string.about_section_build)) }
    miuixSettingsSectionCardItem("About:build") {
        val actions = rememberSettingsAboutActions(devModeEnabled, onDevModeChange, onInlineMessageChange, onShowMessage)
        SettingsAboutBuildRows(devModeEnabled, actions, highlight)
    }
    item(key = "About:project-title") { MiuixSettingsSectionIntro(stringResource(R.string.about_section_project)) }
    miuixSettingsSectionCardItem("About:project") {
        val actions = rememberSettingsAboutActions(devModeEnabled, onDevModeChange, onInlineMessageChange, onShowMessage)
        SettingsAboutProjectRows(actions)
    }
    item(key = "About:footer") { SettingsAboutFooter() }
}

@Composable
private fun SettingsAboutIconEntry(highlight: SettingsAboutHighlight) {
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking) AppIconSheet(onDismiss = { picking = false })
    AboutRow(
        glyphKey = "about_app_icon",
        icon = Icons.Outlined.Palette,
        title = stringResource(R.string.app_icon_title),
        supporting = stringResource(rememberAppIconSelection().titleRes),
        modifier = Modifier.settingsHighlightTarget(
            targetId = "manual:about_app_icon",
            highlightTargetId = highlight.targetId,
            highlightPulse = highlight.pulse,
            onHighlightFinished = highlight.onFinished
        ),
        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        onClick = { picking = true }
    )
}

@Composable
private fun SettingsAboutUpdateEntry() {
    val context = LocalContext.current
    val manager = remember(context) { AppUpdateManager.get(context) }
    val repository = rememberAutoSettingSpecRepository()
    val schema = AutoSettingsSchema.appUpdate
    val state by manager.state.collectAsState()
    val channelValue by remember(repository) { repository.flow(schema.updateChannel) }.collectAsState(null)
    val presentation = appUpdateStatusPresentation(state)
    val highlighted = presentation.tone == AppUpdateTone.Accent
    val detail = state.offeredVersion ?: stringResource(AppUpdateChannel.fromStorage(channelValue).labelRes())
    val navigate = LocalSettingsPageNavigator.current

    ListItem(
        modifier = Modifier.settingsItemClickable { navigate?.invoke(SettingsPage.AppUpdate) },
        leadingContent = {
            SettingRowIcon(
                key = "about_update",
                imageVector = Icons.Outlined.SystemUpdate,
                contentDescription = null,
                tint = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        },
        headlineContent = { Text(stringResource(CoreCommonR.string.settings_app_update)) },
        supportingContent = {
            Text(
                text = "${stringResource(presentation.titleRes)} · $detail",
                color = if (highlighted) MaterialTheme.colorScheme.primary else Color.Unspecified
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (highlighted) {
                    Icon(
                        imageVector = Icons.Outlined.NewReleases,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
private fun SettingsAboutBuildRows(
    devModeEnabled: Boolean,
    actions: SettingsAboutActions,
    highlight: SettingsAboutHighlight
) {
    val versionSuffix = if (devModeEnabled) {
        " (${stringResource(CoreCommonR.string.settings_version_debug_suffix)})"
    } else {
        ""
    }
    val versionName = BuildConfig.VERSION_NAME + versionSuffix
    val buildTime = convertTimestampToDate(BuildConfig.BUILD_TIMESTAMP)
    AboutRow(
        glyphKey = "about_version",
        icon = Icons.Outlined.Update,
        title = stringResource(CoreCommonR.string.common_version),
        supporting = versionName,
        modifier = Modifier.settingsHighlightTarget(
            targetId = "manual:about_debug",
            highlightTargetId = highlight.targetId,
            highlightPulse = highlight.pulse,
            onHighlightFinished = highlight.onFinished
        ),
        onClick = {
            actions.onCopyValue(versionName)
            actions.onVersionClick()
        }
    )
    AboutRow(
        glyphKey = "about_build_uuid",
        icon = Icons.Outlined.Verified,
        title = stringResource(CoreCommonR.string.settings_build_uuid),
        supporting = BuildConfig.BUILD_UUID,
        monospace = true,
        onClick = { actions.onCopyValue(BuildConfig.BUILD_UUID) }
    )
    AboutRow(
        glyphKey = "about_build_time",
        icon = Icons.Outlined.Timer,
        title = stringResource(CoreCommonR.string.common_build_time),
        supporting = buildTime,
        onClick = { actions.onCopyValue(buildTime) }
    )
}

@Composable
private fun SettingsAboutProjectRows(actions: SettingsAboutActions) {
    AboutRow(
        glyphKey = "about_source_code",
        icon = Icons.Outlined.Code,
        title = stringResource(R.string.about_source_code),
        supporting = stringResource(CoreCommonR.string.settings_github_repo_url),
        external = true,
        onClick = { actions.onOpenUrl(NeriPlayerLinks.REPOSITORY) }
    )
    AboutRow(
        glyphKey = "about_releases",
        icon = Icons.Outlined.NewReleases,
        title = stringResource(R.string.about_releases),
        supporting = stringResource(R.string.about_releases_desc),
        external = true,
        onClick = { actions.onOpenUrl(NeriPlayerLinks.RELEASES) }
    )
    AboutRow(
        glyphKey = "about_issues",
        icon = Icons.Outlined.BugReport,
        title = stringResource(R.string.about_issues),
        supporting = stringResource(R.string.about_issues_desc),
        external = true,
        onClick = { actions.onOpenUrl(NeriPlayerLinks.ISSUES) }
    )
    AboutRow(
        glyphKey = "about_license",
        icon = Icons.Outlined.Gavel,
        title = stringResource(R.string.about_license),
        supporting = stringResource(R.string.about_license_desc),
        external = true,
        onClick = { actions.onOpenUrl(NeriPlayerLinks.LICENSE) }
    )
    AboutRow(
        glyphKey = "about_third_party",
        icon = Icons.Outlined.Description,
        title = stringResource(R.string.about_third_party),
        supporting = stringResource(R.string.about_third_party_desc),
        external = true,
        onClick = { actions.onOpenUrl(NeriPlayerLinks.THIRD_PARTY_LICENSES) }
    )
}

@Composable
private fun AboutRow(
    glyphKey: String,
    icon: ImageVector,
    title: String,
    supporting: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    monospace: Boolean = false,
    external: Boolean = false,
    trailingIcon: ImageVector? = if (external) Icons.AutoMirrored.Outlined.OpenInNew else null
) {
    ListItem(
        modifier = modifier.settingsItemClickable(onClick = onClick),
        leadingContent = {
            SettingRowIcon(
                key = glyphKey,
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface
            )
        },
        headlineContent = { Text(title) },
        supportingContent = {
            Text(
                text = supporting,
                fontFamily = if (monospace) FontFamily.Monospace else null,
                style = if (monospace) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium
            )
        },
        trailingContent = trailingIcon?.let { image ->
            {
                Icon(
                    imageVector = image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(if (external) 18.dp else 24.dp)
                )
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
private fun SettingsAboutFooter() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AppUpdateChip(stringResource(R.string.about_app_footer))
        Text(
            text = stringResource(R.string.about_copyright),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            textAlign = TextAlign.Center
        )
    }
}
