package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem
import moe.ouom.neriplayer.ui.settings.route.AppAppearanceSettingsActions

@Composable
internal fun SettingsBackgroundImageSection(
    imageUri: String?,
    draft: SettingsBackgroundImageDraft,
    actions: AppAppearanceSettingsActions,
    onPick: () -> Unit,
    onClear: () -> Unit
) {
    SettingChoiceRow(
        key = AutoSettingsKeys.BACKGROUND_IMAGE_URI,
        value = stringResource(
            if (imageUri != null) {
                CoreCommonR.string.settings_background_change
            } else {
                CoreCommonR.string.settings_background_select
            }
        ),
        icon = rememberVectorPainter(Icons.Outlined.Wallpaper),
        onClick = onPick
    )
    LazyAnimatedVisibility(visible = imageUri != null) {
        Column {
            MiuixSettingsTextButton(onClick = onClear) {
                Text(stringResource(CoreCommonR.string.background_clear))
            }
            AutoSettingsListItem(
                setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.BACKGROUND_IMAGE_BLUR),
                showDefaultIcon = false,
                supportingContent = {
                    MiuixSettingsSlider(
                        value = draft.blur,
                        onValueChange = { draft.blur = it },
                        onValueChangeFinished = {
                            actions.onBackgroundImageBlurChange(draft.blur)
                            actions.onBackgroundImageBlurChangeFinished(draft.blur)
                        },
                        valueRange = 0f..25f
                    )
                }
            )
            AutoSettingsListItem(
                setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.BACKGROUND_IMAGE_ALPHA),
                showDefaultIcon = false,
                supportingContent = {
                    MiuixSettingsSlider(
                        value = draft.alpha,
                        onValueChange = {
                            draft.alpha = it
                            actions.onBackgroundImageAlphaChange(it)
                        },
                        onValueChangeFinished = { actions.onBackgroundImageAlphaChangeFinished(draft.alpha) },
                        valueRange = 0.1f..1.0f
                    )
                }
            )
        }
    }
}
