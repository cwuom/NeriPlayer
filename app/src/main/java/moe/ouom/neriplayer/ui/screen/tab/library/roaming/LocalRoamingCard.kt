package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.roaming.RoamingState
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.ui.component.common.RollingNumber
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.component.common.SwappingText
import moe.ouom.neriplayer.ui.component.control.cleanCardColor
import moe.ouom.neriplayer.ui.component.insight.labelRes
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.hapticClick
import moe.ouom.neriplayer.ui.screen.tab.home.HomeOverImageCardAlpha
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

@Immutable
internal class LocalRoamingActions(
    val onChoose: (RoamingChoice) -> Unit,
    val onStart: (RoamingChoice) -> Unit,
    val onStop: () -> Unit,
    val onPickSources: () -> Unit,
    val onPrepare: () -> Unit
)

private val BarsHeight = 104.dp
private val WideBarsHeight = 168.dp

private val stageColor: Color
    @Composable get() {
        val color = if (NeriDesign.isClean) cleanCardColor else MaterialTheme.colorScheme.surfaceContainerLow
        return if (LocalHasCustomBackground.current) color.copy(alpha = color.alpha * HomeOverImageCardAlpha) else color
    }

/** 漫游分区最上面的卡片：选心情、场景、类型和范围，然后开始。分析过的歌不够时换成预处理的入口 */
@Composable
internal fun LocalRoamingCard(
    choice: RoamingChoice,
    catalog: RoamingCatalog<SongItem>?,
    state: RoamingState<RoamingChoice>,
    actions: LocalRoamingActions,
    stage: RoamingStage,
    modifier: Modifier = Modifier,
    wide: Boolean = false
) {
    val tokens = NeriDesign.tokens
    Surface(modifier.fillMaxWidth(), shape = if (tokens.isClean) tokens.cardShape else tokens.groupShape, color = stageColor) {
        if (wide) Row(verticalAlignment = Alignment.CenterVertically) {
            StageTop(choice, catalog, state, actions, stage, Modifier.weight(1f), wide = true)
            StageBottom(choice, catalog, state, actions, stage, Modifier.weight(1.2f).padding(top = 18.dp))
        } else Column {
            StageTop(choice, catalog, state, actions, stage)
            StageBottom(choice, catalog, state, actions, stage)
        }
    }
}

@Composable
private fun StageTop(
    choice: RoamingChoice, catalog: RoamingCatalog<SongItem>?, state: RoamingState<RoamingChoice>, actions: LocalRoamingActions, stage: RoamingStage,
    modifier: Modifier = Modifier, wide: Boolean = false
) = Column(modifier.padding(start = StageInset, end = StageInset, top = 18.dp, bottom = if (wide) 18.dp else 0.dp)) {
    val colors = MaterialTheme.colorScheme
    val ready = catalog?.ready != false
    val title = state.mode?.let { mode ->
        stringResource(if (state.starting) CoreCommonR.string.roaming_card_starting_subtitle else CoreCommonR.string.roaming_card_active_subtitle, roamingChoiceLabel(mode))
    } ?: stringResource(if (ready) CoreCommonR.string.local_roaming_mood else CoreCommonR.string.local_roaming_title)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        // 换字时宽度在变，直接占满会被居中摆放而左右窜，所以外面套一层
        Box(Modifier.weight(1f).semantics { heading() }) {
            SwappingText(
                title, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                if (state.mode != null) colors.primary else colors.onSurface,
                // 选了什么下面都标着，标题不必为它换行
                maxLines = if (state.mode != null) 1 else 2
            )
        }
        if (catalog?.ready == true) RollingText(
            stringResource(CoreCommonR.string.local_roaming_matches, remember(catalog, choice) { catalog.countOf(choice) }),
            MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
        )
    }
    MoodBarsCanvas(
        height = stage::heightAt, lit = stage::litBars, color = stage::color, idle = colors.onSurface.copy(alpha = 0.16f),
        modifier = Modifier
            .then(if (ready) Modifier.turnsWheel(stage.wheel, chooseMood(choice, actions)) else Modifier)
            .padding(vertical = 14.dp).fillMaxWidth().height(if (wide) WideBarsHeight else BarsHeight)
    )
}

@Composable
private fun StageBottom(
    choice: RoamingChoice, catalog: RoamingCatalog<SongItem>?, state: RoamingState<RoamingChoice>, actions: LocalRoamingActions, stage: RoamingStage,
    modifier: Modifier = Modifier
) = Column(modifier.padding(bottom = 18.dp)) {
    val locked = catalog?.takeUnless { it.ready }
    // 正在退场的那份还用自己的数字，不会一下子变空
    AnimatedContent(locked, transitionSpec = { unfold() }, contentKey = { it == null }, label = "roaming-stage-body") { short ->
        if (short == null) StageChoices(choice, catalog, stage.wheel, actions) else LockedCount(short)
    }
    ScopeRow(choice, actions.onPickSources)
    val button = Modifier.padding(start = StageInset, end = StageInset, top = 8.dp).fillMaxWidth()
    when {
        locked == null -> RoamingButton(
            active = state.mode != null, starting = state.starting, enabled = catalog != null && remember(catalog, choice) { catalog.countOf(choice) } > 0,
            onStart = { actions.onStart(choice) }, onStop = actions.onStop, modifier = button
        )
        // 歌本来就太少时预处理也没用，不给入口
        !locked.tooSmall -> HapticButton(actions.onPrepare, button.heightIn(min = RoamingButtonHeight)) {
            ButtonContent(Icons.Outlined.LibraryMusic, stringResource(CoreCommonR.string.local_roaming_prepare))
        }
    }
}

/** 高度先变，内容跟着露出来。超出的部分要切掉，不然会叠到下面那一行上 */
private fun <S> AnimatedContentTransitionScope<S>.unfold(): ContentTransform =
    (fadeIn(tween(240, delayMillis = 60)) togetherWith fadeOut(tween(90))).using(SizeTransform(clip = true) { _, _ -> NeriMotion.snappy() })

/** 点的还是原来那个时不用重新开始 */
private fun chooseMood(choice: RoamingChoice, actions: LocalRoamingActions): (Int) -> Unit = { index ->
    if (StageMoods[index] != choice.feeling) actions.onChoose(choice.copy(feeling = StageMoods[index]))
}

@Composable
private fun StageChoices(choice: RoamingChoice, catalog: RoamingCatalog<SongItem>?, wheel: MoodWheelState, actions: LocalRoamingActions) {
    val any = stringResource(CoreCommonR.string.local_roaming_any)
    // 换了范围以后选过的类型可能凑不成歌单了，仍然摆出来，不然看不出为什么没有歌
    val kinds = remember(catalog, choice.kinds) { catalog?.kinds.orEmpty().let { kinds -> (choice.kinds - kinds.toSet()).sortedWith(RoamingKind.Order) + kinds } }
    val labelWidth = widestLabel(CoreCommonR.string.roaming_group_scene, CoreCommonR.string.local_roaming_kind)
    Column {
        MoodWheel(
            wheel, StageMoods.map { mood -> mood?.let { stringResource(it.face.labelRes()) } ?: any }, MaterialTheme.colorScheme.onSurface, StageInset,
            chooseMood(choice, actions), Modifier.fillMaxWidth().padding(bottom = 8.dp)
        )
        RoamingChipRow(
            stringResource(CoreCommonR.string.roaming_group_scene), labelWidth, RoamingScene.entries.map { stringResource(it.labelRes()) },
            chosen = setOfNotNull(choice.scene?.ordinal)
        ) { actions.onChoose(choice.copy(scene = RoamingScene.entries[it].takeIf { scene -> scene != choice.scene })) }
        if (kinds.isNotEmpty()) RoamingChipRow(
            stringResource(CoreCommonR.string.local_roaming_kind), labelWidth, kinds.map { roamingKindLabel(it) },
            chosen = kinds.indices.filterTo(HashSet()) { kinds[it] in choice.kinds }
        ) { actions.onChoose(choice.copy(kinds = if (kinds[it] in choice.kinds) choice.kinds - kinds[it] else choice.kinds + kinds[it])) }
    }
}

@Composable
private fun ScopeRow(choice: RoamingChoice, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = hapticClick(LocalContext.current, HapticFeedbackEffect.Click, onClick))
            .heightIn(min = StageRowHeight)
            .padding(start = StageInset, end = StageInset - 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoamingRowLabel(stringResource(CoreCommonR.string.local_roaming_scope), Modifier.weight(1f))
        Text(
            if (choice.sources.isEmpty()) stringResource(CoreCommonR.string.local_roaming_scope_all)
            else stringResource(CoreCommonR.string.local_roaming_scope_count, choice.sources.size),
            color = colors.onSurface, style = MaterialTheme.typography.bodyMedium
        )
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
    }
}

/** 分析了多少首、要多少首。上面亮着的音柱和这里的数字是一回事 */
@Composable
private fun LockedCount(catalog: RoamingCatalog<SongItem>) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(start = StageInset, end = StageInset, bottom = 8.dp)) {
        if (!catalog.tooSmall) {
            val spoken = stringResource(CoreCommonR.string.local_roaming_analyzed, catalog.tracks.size, catalog.required)
            val style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum")
            Row(Modifier.clipToBounds().clearAndSetSemantics { text = AnnotatedString(spoken) }) {
                RollingNumber(catalog.tracks.size, style, colors.onSurface, Modifier.alignByBaseline())
                Text("/${catalog.required}", Modifier.alignByBaseline(), color = colors.onSurfaceVariant, style = style)
            }
        }
        Text(
            if (catalog.tooSmall) stringResource(CoreCommonR.string.local_roaming_too_small, RoamingCatalog.MIN_TRACKS)
            else stringResource(CoreCommonR.string.local_roaming_locked),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium
        )
    }
}
