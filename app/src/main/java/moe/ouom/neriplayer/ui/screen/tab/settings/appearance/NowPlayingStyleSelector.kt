package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylMock
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget

/** 播放页的两种样子，各画一张小图，点一下就换 */
@Composable
internal fun NowPlayingStyleSelector(style: NowPlayingStyle, onChange: (NowPlayingStyle) -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.settingsHighlightTarget("setting:" + AutoSettingsKeys.NOWPLAYING_STYLE.name)
            .fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        NowPlayingStyle.entries.forEach { option ->
            val vinyl = option == NowPlayingStyle.VINYL
            StylePreviewTile(
                title = stringResource(if (vinyl) CoreCommonR.string.nowplaying_style_vinyl else CoreCommonR.string.nowplaying_style_cover),
                description = stringResource(
                    if (vinyl) CoreCommonR.string.nowplaying_style_vinyl_desc else CoreCommonR.string.nowplaying_style_cover_desc
                ),
                selected = option == style,
                modifier = Modifier.weight(1f).testTag("nowPlayingStyle_" + option.id),
                onClick = {
                    if (option != style) {
                        context.performHapticFeedback()
                        onChange(option)
                    }
                }
            ) { if (vinyl) VinylPageMock() else CoverPageMock() }
        }
    }
}

@Composable
private fun CoverPageMock() = PageMock {
    Box(MockCover.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer))
    Spacer(Modifier.weight(1f))
    TitleMock(heart = false)
    Spacer(Modifier.weight(1f))
    KeysMock(count = 5, side = 5.dp, middle = 11.dp)
    Spacer(Modifier.weight(1f))
    KeysMock(count = 5, side = 4.dp, middle = 4.dp, strength = 0.28f)
}

@Composable
private fun VinylPageMock() = PageMock {
    VinylMock(MaterialTheme.colorScheme.primaryContainer, MockCover)
    Spacer(Modifier.weight(1f))
    TitleMock(heart = true)
    Spacer(Modifier.weight(1f))
    MockBar(1f, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f), 2)
    Spacer(Modifier.weight(1f))
    KeysMock(count = 5, side = 5.dp, middle = 11.dp)
}

@Composable
private fun PageMock(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.clearAndSetSemantics {}.fillMaxSize().clip(RoundedCornerShape(16.dp))
            .background(lerp(colors.surface, colors.primary, 0.06f)).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 顶栏的位置，选中的勾就落在这一行，不会盖住唱臂
        Box(Modifier.align(Alignment.Start).size(5.dp).clip(CircleShape).background(colors.onSurface.copy(alpha = 0.28f)))
        Spacer(Modifier.height(13.dp))
        content()
    }
}

private val MockCover = Modifier.fillMaxWidth(0.86f).aspectRatio(1f)

@Composable
private fun TitleMock(heart: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            MockBar(0.62f, colors.onSurface.copy(alpha = 0.7f), 6)
            MockBar(0.4f, colors.onSurfaceVariant.copy(alpha = 0.4f), 4)
        }
        if (heart) Box(Modifier.size(7.dp).clip(CircleShape).background(colors.primary))
    }
}

@Composable
private fun KeysMock(count: Int, side: Dp, middle: Dp, strength: Float = 0.6f) {
    val ink = MaterialTheme.colorScheme.onSurface.copy(alpha = strength)
    Row(Modifier.fillMaxWidth().height(middle), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        repeat(count) { index ->
            Box(Modifier.size(if (index == count / 2) middle else side).clip(CircleShape).background(ink))
        }
    }
}
