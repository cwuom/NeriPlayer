package moe.ouom.neriplayer.ui.screen.tab.settings.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.mod.page.ModHomes
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.control.RadioButton
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.ModSettingRows
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsListSpacing
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

/** 首页的设置要说的事。[asking] 是想要首页也得到了许可的，[owner] 是现在用着的那个 */
internal class HomeTakeover(val asking: List<InstalledMod>, val owner: InstalledMod?) {
    /** 整个换掉了，平时的设置暂时用不上。只是排一排的时候它们照样有用 */
    val replaced: Boolean = owner?.contributions?.home?.page != null

    /** 只有一个而且正用着时，没有什么可选的 */
    val pickable: Boolean = owner == null || asking.size > 1

    val explanation: Int = when {
        owner == null -> CoreCommonR.string.mod_home_free
        replaced -> CoreCommonR.string.mod_home_replaced
        else -> CoreCommonR.string.mod_home_arranged
    }
}

internal fun homeTakeover(mods: List<InstalledMod>): HomeTakeover = HomeTakeover(ModHomes.asking(mods), ModHomes.owner(mods))

/**
 * 首页各部分的设置
 *
 * 没有模组想要首页时就是 [native] 这一张卡。有的话上面说明首页现在归谁、怎么要回来，[native] 看得到但是改不了，
 * 存着的值都不动，下面接着那个模组自己的设置
 */
@Composable
internal fun SettingsHomeSections(modifier: Modifier = Modifier, native: @Composable () -> Unit) {
    val mods = LocalSongMenuMods.current
    val installed = mods?.manager?.mods?.collectAsStateWithLifecycle()?.value.orEmpty()
    val takeover = remember(installed) { homeTakeover(installed) }
    val spacing = settingsListSpacing
    Column(modifier.fillMaxWidth()) {
        HomeSettingsPart(takeover.takeIf { it.asking.isNotEmpty() }, PaddingValues(bottom = spacing)) { shown ->
            HomeTakeoverCard(shown) { mods?.manager?.homeDesk?.choose(it) }
        }
        MiuixSettingsSectionCard {
            val owner = takeover.owner?.takeIf { takeover.replaced }
            OutOfUse(owner?.let { stringResource(takeover.explanation, it.manifest.name) }, native)
        }
        HomeSettingsPart(takeover.owner?.takeIf { it.manifest.settings.isNotEmpty() }, PaddingValues(top = spacing)) { owner ->
            if (mods != null) key(owner.id) { HomeModSettings(owner, mods) }
        }
    }
}

/** 收起的时候仍然画着最后那一次的内容，不会先空掉再收 */
@Composable
private fun <T : Any> HomeSettingsPart(value: T?, padding: PaddingValues, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    AnimatedVisibility(
        value != null, enter = fadeIn(NeriMotion.smooth()) + expandVertically(NeriMotion.smooth()),
        exit = fadeOut(NeriMotion.snappy()) + shrinkVertically(NeriMotion.smooth())
    ) { Box(Modifier.padding(padding)) { last?.let { content(it) } } }
}

/** 谁拿着首页必须由应用自己来说，模组改不到这里的文字 */
@Composable
private fun HomeTakeoverCard(takeover: HomeTakeover, onChoose: (String?) -> Unit) = OriginalAppText {
    MiuixSettingsSectionCard {
        MiuixSettingsSectionIntro(
            stringResource(CoreCommonR.string.mod_home_title), stringResource(takeover.explanation, takeover.owner?.manifest?.name.orEmpty())
        )
        takeover.asking.forEach { mod ->
            HomeModRow(mod, isOwner = mod.id == takeover.owner?.id, onChoose = if (takeover.pickable) ({ onChoose(mod.id) }) else null)
        }
        if (takeover.owner != null) MiuixSettingsOutlinedButton(
            { onChoose(null) }, Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 12.dp)
        ) { Text(stringResource(CoreCommonR.string.mod_home_own)) }
    }
}

@Composable
private fun HomeModRow(mod: InstalledMod, isOwner: Boolean, onChoose: (() -> Unit)?) = ModRow(
    mod.manifest.name,
    if (onChoose == null) Modifier else Modifier.semantics { selected = isOwner; role = Role.RadioButton },
    mod.manifest.description, descriptionLines = 2, leading = { ModAvatar(mod.manifest, 40.dp) }, onClick = onChoose
) { if (onChoose != null) RadioButton(selected = isOwner, onClick = null) }

/** 看得到，改不了。[reason] 为空时照常可用，读屏只念这一句，键盘和手柄也走不进去 */
@Composable
private fun OutOfUse(reason: String?, content: @Composable () -> Unit) = Box {
    val alpha by animateFloatAsState(if (reason == null) 1f else OUT_OF_USE_ALPHA, NeriMotion.smooth(), label = "home settings")
    val blocked = if (reason == null) Modifier else Modifier.clearAndSetSemantics {
        contentDescription = reason
        disabled()
    }.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup()
    Box((if (alpha == 1f) Modifier else Modifier.alpha(alpha)).then(blocked)) { content() }
    // 盖在上面的一层接住点按，列表仍然能滚动
    if (reason != null) Spacer(Modifier.matchParentSize().pointerInput(Unit) {})
}

/** 和模组详情页里的是同一份设置，在哪边改都一样 */
@Composable
private fun HomeModSettings(mod: InstalledMod, mods: AppMods) {
    val viewModel = viewModel(key = "home-mod-settings") { ModsViewModel(mods.manager, mods.scripts) }
    val values by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    LaunchedEffect(viewModel, mod.id) { viewModel.loadSettings(mod.id) }
    LaunchedEffect(viewModel, context, resources) { viewModel.messages.collect { AppFeedback.show(context, it.resolve(resources)) } }
    OriginalAppText {
        MiuixSettingsSectionCard {
            MiuixSettingsSectionIntro(stringResource(CoreCommonR.string.mod_home_settings_of, mod.manifest.name))
            ModSettingRows(mod.manifest.settings, values, running = mod.running, onPress = { mods.pressSetting(mod.id, it) }) { key, value ->
                viewModel.setSetting(mod.id, key, value)
            }
        }
    }
}

private const val OUT_OF_USE_ALPHA = 0.38f
