package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.content.res.Configuration
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.ViewWeek
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WidthFull
import moe.ouom.neriplayer.ui.component.control.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_LEFT
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_RIGHT
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_OUTLINE
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import kotlin.math.roundToInt

/** 二级页：预览、开关和交互方式；样式与位置收进各自的三级页 */
@Composable
internal fun SettingsFloatingLyricsSection(
    preferences: FloatingLyricsPreferences,
    onPreferencesChange: (FloatingLyricsPreferences) -> Unit
) {
    val editor = rememberFloatingLyricsEditor(preferences, onPreferencesChange)
    val current = editor.committed
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var overlayPermissionGranted by remember {
        mutableStateOf(FloatingLyricsOverlayManager.hasOverlayPermission(context))
    }
    DisposableEffect(context, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayPermissionGranted = FloatingLyricsOverlayManager.hasOverlayPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val openSettingsPage = LocalSettingsPageNavigator.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!current.sideIsland.enabled) {
            FloatingLyricsPreview(
                preferences = current,
                isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
        FloatingLyricsSwitchListItem(
            title = stringResource(CoreCommonR.string.settings_floating_lyrics_enable),
            description = if (overlayPermissionGranted) {
                stringResource(CoreCommonR.string.settings_floating_lyrics_enable_desc)
            } else {
                stringResource(CoreCommonR.string.settings_floating_lyrics_permission_required)
            },
            icon = Icons.Outlined.PictureInPictureAlt,
            checked = current.enabled,
            targetId = "setting:floating_lyrics_enabled",
            onCheckedChange = { enabled ->
                if (enabled && !overlayPermissionGranted) {
                    FloatingLyricsOverlayManager.openOverlayPermissionSettings(context)
                }
                editor.update { it.copy(enabled = enabled) }
            }
        )
        AnimatedVisibility(visible = current.enabled && !overlayPermissionGranted) {
            OverlayPermissionBanner(
                onGrant = { FloatingLyricsOverlayManager.openOverlayPermissionSettings(context) }
            )
        }
        FloatingLyricsSegmentedListItem(
            title = stringResource(CoreCommonR.string.settings_floating_lyrics_mode),
            icon = Icons.Outlined.ViewWeek,
            labels = listOf(
                stringResource(CoreCommonR.string.settings_floating_lyrics_mode_text),
                stringResource(CoreCommonR.string.settings_floating_lyrics_mode_side_island)
            ),
            selectedIndex = if (current.sideIsland.enabled) 1 else 0,
            onSelectedIndexChange = { index ->
                editor.update { it.copy(sideIsland = it.sideIsland.copy(enabled = index == 1)) }
            }
        )
        AnimatedVisibility(visible = current.sideIsland.enabled) {
            Text(
                text = stringResource(CoreCommonR.string.settings_floating_lyrics_side_island_guide),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
        if (openSettingsPage != null && !current.sideIsland.enabled) {
            FloatingLyricsNavigationListItem(
                title = stringResource(SettingsPage.FloatingLyricsStyle.titleRes),
                description = current.styleSummary(),
                icon = Icons.Outlined.TextFields,
                onClick = { openSettingsPage(SettingsPage.FloatingLyricsStyle) }
            )
            FloatingLyricsNavigationListItem(
                title = stringResource(SettingsPage.FloatingLyricsPosition.titleRes),
                description = current.positionSummary(),
                icon = Icons.Outlined.WidthFull,
                onClick = { openSettingsPage(SettingsPage.FloatingLyricsPosition) }
            )
        }
        FloatingLyricsSwitchListItem(
            title = stringResource(CoreCommonR.string.settings_floating_lyrics_hide_on_pause),
            description = stringResource(CoreCommonR.string.settings_floating_lyrics_hide_on_pause_desc),
            icon = Icons.Outlined.Pause,
            checked = current.hideOnPause,
            targetId = "setting:floating_lyrics_hide_on_pause",
            onCheckedChange = { hideOnPause -> editor.update { it.copy(hideOnPause = hideOnPause) } }
        )
        FloatingLyricsSwitchListItem(
            title = stringResource(CoreCommonR.string.settings_floating_lyrics_hide_in_app),
            description = stringResource(CoreCommonR.string.settings_floating_lyrics_hide_in_app_desc),
            icon = Icons.Outlined.VisibilityOff,
            checked = current.hideInApp,
            onCheckedChange = { hideInApp -> editor.update { it.copy(hideInApp = hideInApp) } }
        )
        if (!current.sideIsland.enabled) FloatingLyricsTouchSettings(current, editor::update)
    }
}

@Composable
private fun ColumnScope.FloatingLyricsTouchSettings(
    current: FloatingLyricsPreferences,
    onUpdate: ((FloatingLyricsPreferences) -> FloatingLyricsPreferences) -> Unit
) {
    FloatingLyricsSwitchListItem(
        title = stringResource(CoreCommonR.string.settings_floating_lyrics_long_press_drag),
        description = stringResource(CoreCommonR.string.settings_floating_lyrics_long_press_drag_desc),
        icon = Icons.Outlined.OpenWith,
        checked = current.longPressDragEnabled,
        onCheckedChange = { enabled -> onUpdate { it.copy(longPressDragEnabled = enabled) } }
    )
    AnimatedVisibility(visible = !current.longPressDragEnabled) {
        FloatingLyricsSwitchListItem(
            title = stringResource(CoreCommonR.string.settings_floating_lyrics_click_through),
            description = stringResource(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    CoreCommonR.string.settings_floating_lyrics_click_through_desc
                } else {
                    CoreCommonR.string.settings_floating_lyrics_click_through_desc_legacy
                }
            ),
            icon = Icons.Outlined.TouchApp,
            checked = current.clickThroughEnabled,
            onCheckedChange = { enabled -> onUpdate { it.copy(clickThroughEnabled = enabled) } }
        )
    }
}

@Composable
private fun OverlayPermissionBanner(onGrant: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = stringResource(CoreCommonR.string.settings_floating_lyrics_permission_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(onClick = onGrant) {
                Text(stringResource(CoreCommonR.string.settings_floating_lyrics_permission_grant))
            }
        }
    }
}

@Composable
private fun FloatingLyricsPreferences.styleSummary(): String = stringResource(
    CoreCommonR.string.settings_floating_lyrics_style_summary,
    fontSizeSp.roundToInt(),
    stringResource(
        if (renderStyle == FLOATING_LYRICS_RENDER_STYLE_OUTLINE) {
            CoreCommonR.string.settings_floating_lyrics_render_outline
        } else {
            CoreCommonR.string.settings_floating_lyrics_render_shadow
        }
    ),
    stringResource(
        when (sentenceCount) {
            2 -> CoreCommonR.string.settings_floating_lyrics_sentence_two
            3 -> CoreCommonR.string.settings_floating_lyrics_sentence_three
            else -> CoreCommonR.string.settings_floating_lyrics_sentence_one
        }
    )
)

@Composable
private fun FloatingLyricsPreferences.positionSummary(): String = stringResource(
    CoreCommonR.string.settings_floating_lyrics_position_summary,
    maxWidthDp.roundToInt(),
    landscapeMaxWidthDp.roundToInt(),
    stringResource(
        when (alignment) {
            FLOATING_LYRICS_ALIGNMENT_LEFT -> CoreCommonR.string.settings_floating_lyrics_align_left
            FLOATING_LYRICS_ALIGNMENT_RIGHT -> CoreCommonR.string.settings_floating_lyrics_align_right
            else -> CoreCommonR.string.settings_floating_lyrics_align_center
        }
    )
)
