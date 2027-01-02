package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets

private val LargestStage = 380.dp
private val SideBySideWidth = 720.dp
private val SideBySideHeight = 480.dp
private val SideBySideLeastWidth = 600.dp

/** 结果页的字和按钮最多，一共要这么高 */
private val WordsAndButtons = 380.dp

/** 先让字和按钮放得下，图用剩下的；实在太矮时才要上下滑 */
internal fun stageHeight(height: Dp, fontScale: Float): Dp =
    (height - WordsAndButtons * fontScale).coerceIn(height * 0.36f, height * 0.6f)

/** 高是宽的多少倍 */
internal const val STAGE_SHAPE = 1.28f

/** 校准这几页共用的版面：窄的时候图在上，字和按钮在下；宽的时候左右分开 */
@Composable
internal fun CalibrationLayout(topBar: @Composable () -> Unit, stage: @Composable (Modifier) -> Unit, words: @Composable () -> Unit, controls: @Composable () -> Unit) = Scaffold(
    contentWindowInsets = NavigationHostPageContentWindowInsets,
    containerColor = Color.Transparent,
    topBar = topBar
) { padding ->
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding).padding(bottom = LocalMiniPlayerHeight.current)) {
        val sideBySide = maxWidth >= SideBySideWidth || maxHeight < SideBySideHeight && maxWidth >= SideBySideLeastWidth
        if (sideBySide) {
            SideBySide(minOf(LargestStage, maxWidth * 0.42f, maxHeight * 0.94f / STAGE_SHAPE), stage, words, controls)
        } else {
            Stacked(maxHeight, minOf(LargestStage, maxWidth - 48.dp, stageHeight(maxHeight, LocalDensity.current.fontScale) / STAGE_SHAPE), stage, words, controls)
        }
    }
}

@Composable
private fun Stacked(height: Dp, side: Dp, stage: @Composable (Modifier) -> Unit, words: @Composable () -> Unit, controls: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = height).padding(horizontal = 24.dp, vertical = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.SpaceBetween
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        stage(Modifier.size(width = side, height = side * STAGE_SHAPE))
        words()
    }
    Box(Modifier.padding(top = 24.dp)) { controls() }
}

@Composable
private fun SideBySide(side: Dp, stage: @Composable (Modifier) -> Unit, words: @Composable () -> Unit, controls: @Composable () -> Unit) = Row(
    Modifier.fillMaxSize().padding(horizontal = 24.dp),
    horizontalArrangement = Arrangement.spacedBy(24.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { stage(Modifier.size(width = side, height = side * STAGE_SHAPE)) }
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        words()
        controls()
    }
}

@Composable
internal fun Words(title: String, text: String, hint: String? = null, wrong: Boolean = false) = Column(
    Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
) {
    Text(
        title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, if (wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall
    )
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
    if (hint != null) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
}

/** 字长的语言放不下一行时换行 */
@Composable
internal fun SmallButtons(buttons: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) { buttons() }

@Composable
internal fun MainButton(title: Int, enabled: Boolean, onClick: () -> Unit) =
    HapticButton(onClick = onClick, enabled = enabled, modifier = Modifier.widthIn(min = 220.dp).heightIn(min = 52.dp)) { Text(stringResource(title)) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalibrationTopBar(title: Int, onBack: () -> Unit, onSaved: (() -> Unit)? = null) = TopAppBar(
    title = { Text(stringResource(title)) },
    navigationIcon = {
        HapticIconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreCommonR.string.cd_back)) }
    },
    actions = {
        if (onSaved != null) HapticIconButton(onClick = onSaved) { Icon(Icons.Outlined.History, contentDescription = stringResource(CoreCommonR.string.calibration_saved)) }
    },
    windowInsets = WindowInsets.statusBars,
    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
)
