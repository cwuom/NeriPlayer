package moe.ouom.neriplayer.ui.screen.mod.create

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconArt
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconImage
import moe.ouom.neriplayer.ui.playback.visual.mod.modNavSlot
import moe.ouom.neriplayer.ui.screen.mod.ModAvatarFace
import moe.ouom.neriplayer.ui.screen.mod.ModAvatarTile
import moe.ouom.neriplayer.ui.screen.mod.icon.ModIconActions
import moe.ouom.neriplayer.ui.screen.mod.icon.ModIconChooserState
import moe.ouom.neriplayer.ui.screen.mod.icon.ModIconOrigin
import moe.ouom.neriplayer.ui.screen.mod.icon.modIconChooser
import moe.ouom.neriplayer.ui.screen.mod.icon.wide
import moe.ouom.neriplayer.ui.screen.mod.modManifestHue
import moe.ouom.neriplayer.ui.screen.mod.modManifestIcon
import moe.ouom.neriplayer.ui.screen.mod.modTileColor
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateViewModel

@Composable
private fun rememberChooser(create: ModCreateViewModel, origins: List<ModIconOrigin>): ModIconChooserState =
    remember(create.glyphs, origins) { ModIconChooserState(origins, create.glyphs, create.chinese) }

@Composable
private fun ModIconGrid(content: LazyGridScope.() -> Unit) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyVerticalGrid(
        GridCells.Adaptive(56.dp), Modifier.widthIn(max = PAGE_WIDTH).fillMaxHeight(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content
    )
}

// ---------- 模组自己的图标 ----------

@Composable
internal fun ModLookPage(starter: ModStarter, create: ModCreateViewModel) {
    val chooser = rememberChooser(create, ModIconOrigin.entries)
    val form = create.form
    val icon = form.icon ?: starter.manifest.icon
    ModIconGrid {
        wide("preview") { ModLookPreview(starter, create) }
        wide("colors") { ModColorRow(modManifestHue(form.manifest(starter)), automatic = form.color == "") { create.form = create.form.copy(color = it) } }
        modIconChooser(chooser, { it.solid == icon }, ModIconActions(
            onGlyph = { create.form = create.form.copy(icon = it.solid) }, onOwn = { create.form = create.form.copy(icon = it.manifestText) },
            onLetter = { create.form = create.form.copy(icon = "") }
        ))
    }
}

@Composable
private fun ModLookPreview(starter: ModStarter, create: ModCreateViewModel) = Column(
    Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally
) {
    val manifest = create.form.manifest(starter)
    val hue by animateFloatAsState(modManifestHue(manifest), NeriMotion.smooth(), label = "look-hue")
    ModAvatarTile(hue, 92.dp, Modifier.avatarFlight(starter.key)) {
        AnimatedContent(manifest.icon, transitionSpec = { swapTransition() }, contentAlignment = Alignment.Center, label = "look-icon") { icon ->
            ModAvatarFace(remember(icon) { modManifestIcon(icon) }, manifest.name, 92.dp)
        }
    }
    Text(
        stringResource(CoreCommonR.string.mod_create_look_hint), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 只选色相，深浅由应用跟着主题调。第一个是按标识自动算出来的颜色 */
@Composable
private fun ModColorRow(selected: Float, automatic: Boolean, onPick: (String) -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically
) {
    ModColorDot(null, automatic) { onPick("") }
    HUES.forEach { hue ->
        val near = !automatic && abs(hue - selected) < HUE_STEP / 2
        ModColorDot(hue, near) { onPick(hueText(hue)) }
    }
}

internal fun hueText(hue: Float): String = "#%06X".format(Color.hsl(hue, 0.6f, 0.5f).toArgb() and 0xFFFFFF)

@Composable
private fun ModColorDot(hue: Float?, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) place.bringIntoView() }
    val ring by animateDpAsState(if (selected) 3.dp else 0.dp, NeriMotion.snappy(), label = "color-ring")
    val inset by animateDpAsState(if (selected) 6.dp else 2.dp, NeriMotion.bouncy(), label = "color-inset")
    val name = if (hue == null) stringResource(CoreCommonR.string.mod_create_color_auto) else stringResource(CoreCommonR.string.mod_create_color, hue.toInt())
    Box(
        Modifier.bringIntoViewRequester(place).size(44.dp).clip(CircleShape).selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name }
            .then(if (ring > 0.dp) Modifier.border(ring, colors.primary, CircleShape) else Modifier).padding(inset.coerceAtLeast(0.dp)).clip(CircleShape)
            .background(if (hue == null) colors.onSurface.copy(alpha = 0.10f) else modTileColor(hue, colors.surface.luminance() < 0.5f)),
        contentAlignment = Alignment.Center
    ) { if (hue == null) Text("A", style = MaterialTheme.typography.labelLarge) }
}

// ---------- 导航栏的图标 ----------

/** 名字、文字和原来的图标。顺序和真的导航栏一样 */
private class ModNavSlot(destination: Destinations, val icon: ImageVector) {
    val slot = requireNotNull(modNavSlot(destination))
    val title = destination.labelResId
}

private val NAV_SLOTS = listOf(
    ModNavSlot(Destinations.Home, Icons.Outlined.Home), ModNavSlot(Destinations.Explore, Icons.Outlined.Explore),
    ModNavSlot(Destinations.Library, Icons.Outlined.LibraryMusic), ModNavSlot(Destinations.Settings, Icons.Outlined.Settings)
)

@Composable
internal fun ModNavIconPage(create: ModCreateViewModel) {
    val chooser = rememberChooser(create, listOf(ModIconOrigin.Library, ModIconOrigin.Own))
    var slot by remember { mutableStateOf(NAV_SLOTS.first().slot) }
    val icons = create.form.icons.orEmpty()
    val pick = { choice: ModIconChoice -> create.form = create.form.run { copy(icons = this.icons.orEmpty() + (slot to choice)) } }
    ModIconGrid {
        wide("preview") { ModNavPreview(icons, slot) { slot = it } }
        wide("hint") { ModNavHint(slot in icons) { create.form = create.form.run { copy(icons = this.icons.orEmpty() - slot) } } }
        modIconChooser(chooser, { icons[slot] == ModIconChoice(it) }, ModIconActions(
            onGlyph = { pick(ModIconChoice(it)) }, onOwn = { pick(ModIconChoice(it.shapes)) }
        ))
    }
}

@Composable
private fun ModNavHint(changed: Boolean, onReset: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(
        stringResource(CoreCommonR.string.mod_create_nav_hint), Modifier.weight(1f).padding(horizontal = 4.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (changed) MiuixSettingsTextButton(onReset) { Text(stringResource(CoreCommonR.string.mod_create_nav_reset)) }
}

/** 一小块首页：上面是标题，下面是导航栏。点哪个就给哪个挑图标 */
@Composable
private fun ModNavPreview(icons: Map<String, ModIconChoice>, selected: String, onSelect: (String) -> Unit) = Surface(
    Modifier.fillMaxWidth(), CARD, MaterialTheme.colorScheme.surfaceContainerLow
) {
    Column {
        ModHomeTitle(icons[ModIcon.HOME_TITLE], selected == ModIcon.HOME_TITLE) { onSelect(ModIcon.HOME_TITLE) }
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 6.dp, vertical = 8.dp)) {
            NAV_SLOTS.forEach { item ->
                ModNavItem(item, icons[item.slot], item.slot == selected, Modifier.weight(1f)) { onSelect(item.slot) }
            }
        }
    }
}

@Composable
private fun ModHomeTitle(choice: ModIconChoice?, selected: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(selected, role = Role.Tab, onClick = onClick).padding(horizontal = 18.dp, vertical = 16.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically
) {
    Text(stringResource(CoreCommonR.string.home_greeting_morning), style = MaterialTheme.typography.titleLarge)
    ModPickedIcon(selected) {
        if (choice == null) Text("+", style = MaterialTheme.typography.titleMedium) else ModChosenIcon(choice, selected)
    }
}

@Composable
private fun ModNavItem(item: ModNavSlot, choice: ModIconChoice?, selected: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(
    modifier.clip(CARD).selectable(selected, role = Role.Tab, onClick = onClick).padding(vertical = 6.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally
) {
    ModPickedIcon(selected) {
        if (choice == null) Icon(item.icon, null, Modifier.size(24.dp)) else ModChosenIcon(choice, selected)
    }
    Text(stringResource(item.title), style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

/** 正在挑的那个垫一块颜色 */
@Composable
private fun ModPickedIcon(selected: Boolean, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (selected) colors.primary.copy(alpha = 0.16f) else Color.Transparent, label = "nav-back")
    val width by animateDpAsState(if (selected) 58.dp else 40.dp, NeriMotion.bouncy(), label = "nav-width")
    CompositionLocalProvider(LocalContentColor provides if (selected) colors.primary else colors.onSurfaceVariant) {
        Box(Modifier.size(width.coerceAtLeast(0.dp), 32.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun ModChosenIcon(choice: ModIconChoice, selected: Boolean) =
    AnimatedContent(choice, transitionSpec = { swapTransition() }, contentAlignment = Alignment.Center, label = "nav-icon") { shown ->
        ModIconImage(remember(shown) { ModIconArt(shown.icon()) }, null, selected = selected)
    }

private const val HUE_STEP = 30f
private val HUES = List(12) { it * HUE_STEP }
