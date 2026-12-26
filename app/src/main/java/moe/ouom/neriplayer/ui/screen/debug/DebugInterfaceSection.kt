package moe.ouom.neriplayer.ui.screen.debug

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.InterfaceChoiceDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.interfaceChoiceNameRes
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.util.platform.DeviceInterface
import moe.ouom.neriplayer.util.platform.InterfaceChoice

/** 设置里的「界面」在手机上不显示，这里在任何设备上都能换，方便在手机上看电视和车机界面 */
@Composable
internal fun DebugInterfaceSection() {
    val stored by DeviceInterface.choice(LocalContext.current).collectAsStateWithLifecycle()
    val choice = stored ?: InterfaceChoice.Auto
    var choosing by remember { mutableStateOf(false) }
    val title = stringResource(AppR.string.debug_interface_switch)
    MiuixSettingsSectionIntro(
        title = stringResource(AppR.string.debug_section_interface),
        description = stringResource(AppR.string.debug_section_interface_desc)
    )
    MiuixSettingsSectionCard {
        DebugRow(
            glyph = rememberVectorPainter(Icons.Rounded.Tv),
            hue = DebugIndigo,
            title = title,
            description = stringResource(AppR.string.debug_interface_switch_desc, stringResource(interfaceChoiceNameRes(choice))),
            onClick = { choosing = true },
            divider = false
        )
    }
    if (choosing) InterfaceChoiceDialog(title, choice) { choosing = false }
}
