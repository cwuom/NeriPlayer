package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportResult

private val fanCardSize = 136.dp
private val fanCardShape = RoundedCornerShape(26.dp)

/** 导入完成：刚导进来的几张封面像唱片一样摊开，下面是这次的成绩 */
@Composable
internal fun PlaylistImportDoneContent(
    result: PlaylistImportResult,
    coverUrls: List<String?>,
    onOpenPlaylist: () -> Unit,
    onImportAnother: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        appear.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessLow))
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = NeriDesign.tokens.pageHorizontalPadding)
            .padding(top = 20.dp, bottom = LocalMiniPlayerHeight.current + 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ImportCoverFan(coverUrls = coverUrls, progress = appear.value)
        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(AppR.string.playlist_import_done_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(
                if (result.appended) AppR.string.playlist_import_done_appended else AppR.string.playlist_import_done_created,
                result.playlistName
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(28.dp))
        DoneStats(result)
        if (result.skippedCount > 0) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = pluralStringResource(
                    AppR.plurals.playlist_import_done_skipped,
                    result.skippedCount,
                    result.skippedCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(28.dp))
        ImportPrimaryButton(
            text = stringResource(AppR.string.playlist_import_done_open),
            onClick = onOpenPlaylist,
            modifier = Modifier.fillMaxWidth(),
            height = 56.dp
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ImportSoftButton(
                text = stringResource(AppR.string.playlist_import_done_again),
                onClick = onImportAnother,
                modifier = Modifier.weight(1f),
                height = 50.dp
            )
            ImportSoftButton(
                text = stringResource(AppR.string.playlist_import_done_finish),
                onClick = onFinish,
                modifier = Modifier.weight(1f),
                tint = colors.onSurface,
                height = 50.dp
            )
        }
    }
}

@Composable
private fun ImportCoverFan(coverUrls: List<String?>, progress: Float) {
    val colors = MaterialTheme.colorScheme
    Box(modifier = Modifier.fillMaxWidth().height(196.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(280.dp)
                .drawBehind {
                    drawCircle(Brush.radialGradient(listOf(colors.primary.copy(alpha = 0.24f), Color.Transparent)))
                }
        )
        if (coverUrls.size >= 2) {
            FanCard(url = coverUrls[1], rotation = -11f * progress, offsetX = (-66).dp * progress, scale = 0.86f)
        }
        if (coverUrls.size >= 3) {
            FanCard(url = coverUrls[2], rotation = 11f * progress, offsetX = 66.dp * progress, scale = 0.86f)
        }
        FanCard(url = coverUrls.firstOrNull(), rotation = 0f, offsetX = 0.dp, scale = 0.82f + 0.18f * progress)
        Box(
            modifier = Modifier
                .offset(x = 58.dp, y = 60.dp)
                .graphicsLayer {
                    scaleX = progress
                    scaleY = progress
                }
                .size(46.dp)
                .clip(CircleShape)
                .background(colors.background)
                .padding(4.dp)
                .clip(CircleShape)
                .background(importAccentBrush()),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun FanCard(url: String?, rotation: Float, offsetX: Dp, scale: Float) {
    Box(
        modifier = Modifier
            .offset(x = offsetX)
            .graphicsLayer {
                rotationZ = rotation
                scaleX = scale
                scaleY = scale
            }
            .shadow(elevation = 18.dp, shape = fanCardShape, clip = false)
    ) {
        ImportCover(url = url, size = fanCardSize, shape = fanCardShape)
    }
}

@Composable
private fun DoneStats(result: PlaylistImportResult) {
    val colors = MaterialTheme.colorScheme
    ImportPanel(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 18.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            DoneStat(result.addedCount, stringResource(AppR.string.playlist_import_done_stat_added), colors.primary)
            DoneStat(
                result.neteaseCount,
                stringResource(AppR.string.playlist_import_done_stat_netease),
                ImportNeteaseColor
            )
            DoneStat(
                result.bilibiliCount,
                stringResource(AppR.string.playlist_import_done_stat_bilibili),
                ImportBilibiliColor
            )
            DoneStat(result.lyricCount, stringResource(AppR.string.playlist_import_done_stat_lyrics), colors.tertiary)
        }
    }
}

@Composable
private fun RowScope.DoneStat(value: Int, label: String, tint: Color) {
    Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = tint
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}
