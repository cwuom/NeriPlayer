@file:OptIn(ExperimentalSharedTransitionApi::class)

package moe.ouom.neriplayer.ui.screen.mod.create

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.server.MusicServerDialogSystemBars
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateForm
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateStep
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel

/** 新建模组的引导，走完就进入编辑器 */
@Composable
internal fun ModCreateHost(create: ModCreateViewModel, editor: ModEditorViewModel) {
    if (!create.open) return
    val start = { name: String, code: ModPackage ->
        create.close()
        editor.create(name, code)
    }
    val starters = ModStarterPageState(rememberLazyGridState(), remember { ModEntrance() })
    Dialog(create::back, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MusicServerDialogSystemBars()
        ModCreateContent(create, start) { ModStarterPage(create, editor, starters, start) }
    }
}

/** 每一步都长一个样：上面是进度，中间是内容，下面是上一步和下一步，单手就能走完 */
@Composable
internal fun ModCreateContent(create: ModCreateViewModel, onStart: (String, ModPackage) -> Unit, starters: @Composable () -> Unit) {
    val finish = { create.build()?.let { (name, code) -> onStart(name, code) } ?: Unit }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ModCreateBar(create, finish)
            ModCreateProgress(create)
            SharedTransitionLayout(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(create.step, Modifier.fillMaxSize(), { stepTransition() }, label = "mod-create-step") { step ->
                    CompositionLocalProvider(LocalModAvatarFlight provides remember(this) { ModAvatarFlight(this@SharedTransitionLayout, this) }) {
                        ModCreateStepPage(step, create, starters)
                    }
                }
            }
            ModCreateFooter(create, finish)
        }
    }
}

@Composable
private fun ModCreateStepPage(step: ModCreateStep, create: ModCreateViewModel, starters: @Composable () -> Unit) {
    val starter = create.chosen
    if (starter == null || step == ModCreateStep.Start) return starters()
    val change = { form: ModCreateForm -> create.form = form }
    when (step) {
        ModCreateStep.About -> ModAboutPage(starter, create)
        ModCreateStep.Name -> ModNamePage(starter, create.form, change)
        ModCreateStep.Look -> ModLookPage(starter, create)
        ModCreateStep.Icons -> ModNavIconPage(create)
        ModCreateStep.Site -> ModSitePage(create.form, change)
        else -> ModReviewPage(starter, create)
    }
}

internal fun modCreateTitle(step: ModCreateStep): Int = when (step) {
    ModCreateStep.Start -> CoreCommonR.string.mod_create
    ModCreateStep.About -> CoreCommonR.string.mod_create_about
    ModCreateStep.Name -> CoreCommonR.string.mod_create_name_title
    ModCreateStep.Look -> CoreCommonR.string.mod_create_look
    ModCreateStep.Icons -> CoreCommonR.string.mod_create_nav
    ModCreateStep.Site -> CoreCommonR.string.mod_create_site
    ModCreateStep.Review -> CoreCommonR.string.mod_create_review
}

@Composable
private fun ModCreateBar(create: ModCreateViewModel, onFinish: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically
) {
    val first = create.step == ModCreateStep.Start
    HapticIconButton(create::back) {
        AnimatedContent(first, transitionSpec = { swapTransition() }, label = "mod-create-back") { closes ->
            Icon(
                if (closes) Icons.Outlined.Close else Icons.AutoMirrored.Outlined.ArrowBack,
                stringResource(if (closes) CoreCommonR.string.action_close else CoreCommonR.string.action_back)
            )
        }
    }
    AnimatedContent(
        create.step, Modifier.weight(1f).padding(start = 4.dp), { fadeIn() togetherWith fadeOut() }, label = "mod-create-title"
    ) { step -> Text(stringResource(modCreateTitle(step)), style = MaterialTheme.typography.titleLarge) }
    // 熟手不用一步一步走，其余的在代码里都能改
    AnimatedVisibility(!first && create.step != ModCreateStep.Review, enter = fadeIn(), exit = fadeOut()) {
        MiuixSettingsTextButton(onFinish, enabled = create.form.isReady) { Text(stringResource(CoreCommonR.string.mod_create_skip)) }
    }
}

/** 走过的格子填满，正在走的这一格慢慢填上。点走过的格子可以直接回去 */
@Composable
private fun ModCreateProgress(create: ModCreateViewModel) = AnimatedVisibility(
    create.step != ModCreateStep.Start, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()
) {
    val steps = create.steps
    val current = steps.indexOf(create.step)
    val spoken = stringResource(CoreCommonR.string.mod_create_progress, current + 1, steps.size)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp).clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        steps.forEachIndexed { index, step ->
            Box(Modifier.weight(1f).pressable(CircleShape, enabled = index < current) { create.goTo(step) }.padding(vertical = 6.dp)) {
                ModProgressCell(filled = index <= current)
            }
        }
    }
}

@Composable
private fun ModProgressCell(filled: Boolean) {
    val colors = MaterialTheme.colorScheme
    val fraction by animateFloatAsState(if (filled) 1f else 0f, NeriMotion.smooth(), label = "mod-create-cell")
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(colors.onSurface.copy(alpha = 0.10f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(colors.primary))
    }
}

@Composable
private fun ModCreateFooter(create: ModCreateViewModel, onFinish: () -> Unit) = AnimatedVisibility(
    create.step != ModCreateStep.Start, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()
) {
    val last = create.step == ModCreateStep.Review
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MiuixSettingsOutlinedButton(create::back, Modifier.weight(1f).heightIn(min = 50.dp)) {
                Text(stringResource(CoreCommonR.string.mod_create_previous))
            }
            MiuixSettingsButton(
                { if (last) onFinish() else create.next() }, Modifier.weight(1.7f).heightIn(min = 50.dp), enabled = create.form.allows(create.step)
            ) {
                AnimatedContent(last, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "mod-create-next") {
                    Text(stringResource(if (it) CoreCommonR.string.mod_create_start else CoreCommonR.string.mod_create_next))
                }
            }
        }
    }
}

/** 一行字太长不好读，宽屏上收窄 */
internal val PAGE_WIDTH = 600.dp
