package moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.device.isLandscapeDevice
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChevron
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.util.platform.DeviceInterface
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import moe.ouom.neriplayer.util.platform.isTelevision
import moe.ouom.neriplayer.util.platform.readDeviceTraits

/** 手机上用不到电视和车机界面，只有横着装的屏幕和电视才给这一项 */
private fun offersInterfaceChoice(context: Context, choice: InterfaceChoice): Boolean =
    choice != InterfaceChoice.Auto || context.isLandscapeDevice() || isTelevision(readDeviceTraits(context))

@Composable
internal fun InterfaceChoiceSetting() {
    val context = LocalContext.current
    val stored by DeviceInterface.choice(context).collectAsStateWithLifecycle()
    val choice = stored ?: InterfaceChoice.Auto
    if (!remember(context, choice) { offersInterfaceChoice(context, choice) }) return
    var choosing by remember { mutableStateOf(false) }
    val title = stringResource(AppR.string.tv_interface)
    ListItem(
        modifier = Modifier.settingsItemClickable { choosing = true },
        leadingContent = { SettingIcon("tv_interface", rememberVectorPainter(Icons.Rounded.Tv), title) },
        headlineContent = { Text(title) },
        supportingContent = { Text("${stringResource(choice.labelRes)} · ${stringResource(AppR.string.tv_interface_desc)}") },
        trailingContent = { SettingChevron() },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
    if (choosing) InterfaceChoiceDialog(title, choice) { choosing = false }
}

@StringRes
internal fun interfaceChoiceNameRes(choice: InterfaceChoice): Int = choice.labelRes

@Composable
internal fun InterfaceChoiceDialog(title: String, choice: InterfaceChoice, onDismiss: () -> Unit) {
    val context = LocalContext.current
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            ScrollableDialogColumn {
                InterfaceChoice.entries.forEach { option ->
                    MiuixSettingsChoiceRow(
                        title = stringResource(option.labelRes),
                        selected = option == choice,
                        onClick = {
                            onDismiss()
                            DeviceInterface.choose(context, option)
                        }
                    )
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_close)) }
        }
    )
}

internal val InterfaceChoice.labelRes: Int
    @StringRes get() = when (this) {
        InterfaceChoice.Auto -> AppR.string.playlist_import_order_auto
        InterfaceChoice.Touch -> AppR.string.tv_interface_touch
        InterfaceChoice.Tv -> AppR.string.tv_interface_tv
        InterfaceChoice.Car -> AppR.string.tv_interface_car
    }
