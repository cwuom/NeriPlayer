package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.mod.audio.stream.ModLevel
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChevron
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable

/** 一个自己分了音质的模组音源。[picked] 是 null 时跟着应用的设置 */
internal class ModQualityChoice(
    val manifest: ModManifest, val name: String, val levels: List<ModLevel>, val picked: ModLevel?, val icon: ModIcon? = null
)

/** 只有起过自己名字的才列出来，用四个通用档位的一直跟着应用的设置 */
internal fun modQualityChoices(mods: List<InstalledMod>, use: ModQualityUse): List<ModQualityChoice> =
    mods.filter { it.running && it.isGranted(ModPermission.Source) }.mapNotNull { mod ->
        val source = mod.contributions.source
        val levels = ModLevels.of(source).takeIf(ModLevels::named) ?: return@mapNotNull null
        ModQualityChoice(mod.manifest, source?.name ?: mod.manifest.name, levels.all, levels.find(mod.quality.of(use)), source?.icon)
    }

/** 每个自己分了音质的模组音源占一行，接在各个平台后面。没有这样的模组时什么也没有 */
@Composable
internal fun ModQualityRows(use: ModQualityUse) {
    val manager = AppContainer.mods.manager
    val mods by manager.mods.collectAsStateWithLifecycle()
    val choices = remember(mods, use) { modQualityChoices(mods, use) }
    ModQualityRows(choices) { modId, level ->
        manager.setQuality(modId, use, level)
        PlayerScriptPort.modQualityChanged()
    }
}

/** [onChange] 收到模组和选中的档位，跟着应用的设置时档位是 null */
@Composable
internal fun ModQualityRows(choices: List<ModQualityChoice>, onChange: (String, String?) -> Unit) = OriginalAppText {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    choices.forEach { choice -> ModQualityRow(choice) { editing = choice.manifest.id } }
    choices.firstOrNull { it.manifest.id == editing }?.let { choice ->
        ModQualityDialog(choice, onDismiss = { editing = null }) { level ->
            editing = null
            onChange(choice.manifest.id, level)
        }
    }
}

@Composable
private fun ModQualityRow(choice: ModQualityChoice, onClick: () -> Unit) = ListItem(
    modifier = Modifier.settingsItemClickable(onClick = onClick),
    leadingContent = {
        // 写了图标的和内置平台画得一样
        val icon = rememberModIcon(choice.icon)
        if (icon == null) ModAvatar(choice.manifest, 24.dp) else SettingIcon("mod:${choice.manifest.id}", rememberVectorPainter(icon), null)
    },
    headlineContent = { Text(choice.name) },
    supportingContent = { Text(choice.picked?.let { levelTitle(it) } ?: stringResource(CoreCommonR.string.mod_quality_follow)) },
    trailingContent = { SettingChevron() },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent)
)

@Composable
private fun ModQualityDialog(choice: ModQualityChoice, onDismiss: () -> Unit, onSelect: (String?) -> Unit) = QualityOptionsDialog(
    title = choice.name,
    selectedValue = choice.picked?.id.orEmpty(),
    options = listOf("" to stringResource(CoreCommonR.string.mod_quality_follow)) + choice.levels.map { it.id to levelTitle(it) },
    details = choice.levels.associate { it.id to it.detail },
    onDismiss = onDismiss,
    onSelect = { onSelect(it.ifEmpty { null }) }
)

/** 通用档位没有自己的名字，用应用的叫法 */
@Composable
private fun levelTitle(level: ModLevel): String =
    level.title ?: stringResource(AudioQualityPlatform.Netease.options.first { it.first == level.key }.second)
