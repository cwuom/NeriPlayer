package moe.ouom.neriplayer.ui.screen.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.spatial.SpatialAudioDebug
import moe.ouom.neriplayer.core.player.spatial.SpatialAudioStatus
import moe.ouom.neriplayer.core.player.spatial.SpatialSongState
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialSpeed
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialStep
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import java.util.Locale
import moe.ouom.neriplayer.R as AppR

private const val STATUS_REFRESH_MS = 1_000L
private const val SEAT_REFRESH_MS = 100L
private val SpatialHue = Color(0xFF64D2FF)
private val seatNames = listOf(
    AppR.string.debug_spatial_front_left, AppR.string.debug_spatial_front_right, AppR.string.debug_spatial_back_right, AppR.string.debug_spatial_back_left
)

/** 空间音频调试：现在走的是哪条路，方向对不对，预处理每一步要多久 */
@Composable
internal fun SpatialAudioDebugScreen() {
    val status by produceState<SpatialAudioStatus?>(null) {
        while (true) {
            value = SpatialAudioDebug.status()
            delay(STATUS_REFRESH_MS)
        }
    }
    val context = LocalContext.current
    var circling by remember { mutableStateOf(SpatialAudioDebug.circling) }
    val seat = if (circling) rememberSeat() else 0
    // 离开这一页就停，免得忘了关，以后听歌一直在转
    DisposableEffect(Unit) { onDispose { SpatialAudioDebug.circling = false } }
    SpatialAudioDebugContent(
        status = status,
        circling = circling,
        seat = seat,
        onCirclingChange = {
            circling = it
            SpatialAudioDebug.circling = it
        },
        export = { folder -> exportTakes(context.contentResolver, folder) },
        measure = SpatialAudioDebug::measure
    )
}

@Composable
private fun rememberSeat(): Int {
    var seat by remember { mutableIntStateOf(SpatialAudioDebug.seat) }
    LaunchedEffect(Unit) {
        while (true) {
            seat = SpatialAudioDebug.seat
            delay(SEAT_REFRESH_MS)
        }
    }
    return seat
}

@Composable
internal fun SpatialAudioDebugContent(
    status: SpatialAudioStatus?,
    circling: Boolean,
    seat: Int,
    onCirclingChange: (Boolean) -> Unit,
    export: suspend (folder: Uri) -> TakesResult,
    measure: suspend (report: (SpatialSpeed) -> Unit) -> Boolean
) {
    DebugProbePage(stringResource(AppR.string.debug_spatial_title), stringResource(AppR.string.debug_spatial_desc)) {
        if (status != null) StatusSection(status)
        DebugProbeSection(stringResource(AppR.string.debug_spatial_direction)) {
            DebugRow(
                glyph = rememberVectorPainter(Icons.Rounded.SurroundSound),
                hue = SpatialHue,
                title = stringResource(AppR.string.debug_spatial_circle),
                description = when {
                    !circling -> stringResource(AppR.string.debug_spatial_circle_desc)
                    status?.playing != true -> stringResource(AppR.string.debug_spatial_circle_silent)
                    else -> stringResource(AppR.string.debug_spatial_circle_now, stringResource(seatNames[seat]))
                },
                onClick = { onCirclingChange(!circling) },
                trailing = { MiuixSettingsSwitch(checked = circling, onCheckedChange = onCirclingChange) },
                divider = false
            )
        }
        TakesSection(export)
        SpeedSection(status, measure)
    }
}

@Composable
private fun StatusSection(status: SpatialAudioStatus) {
    val context = LocalContext.current
    DebugProbeSection(stringResource(AppR.string.debug_spatial_status)) {
        Fact(AppR.string.debug_spatial_supported, yesNo(status.supported))
        Fact(AppR.string.debug_spatial_ready, yesNo(status.ready))
        Fact(AppR.string.debug_spatial_allowed, yesNo(status.allowed))
        Fact(AppR.string.debug_spatial_song, stringResource(status.song.label))
        Fact(AppR.string.debug_spatial_playing, yesNo(status.playing))
        if (status.refused) Fact(AppR.string.debug_spatial_refused, yesNo(true))
        Fact(
            AppR.string.debug_spatial_stored,
            stringResource(AppR.string.debug_spatial_stored_value, status.storedSongs, Formatter.formatShortFileSize(context, status.storedBytes))
        )
        SpatialReport(status.system)
    }
}

private val SpatialSongState.label: Int
    get() = when (this) {
        SpatialSongState.NO_SONG -> AppR.string.debug_spatial_song_none
        SpatialSongState.NOT_PREPARED -> AppR.string.debug_spatial_song_unprepared
        SpatialSongState.PLACED -> AppR.string.debug_spatial_song_placed
    }

@Composable
private fun yesNo(value: Boolean): String = stringResource(if (value) AppR.string.debug_usb_exclusive_yes else AppR.string.debug_usb_exclusive_no)

@Composable
private fun Fact(label: Int, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SpatialReport(text: String) = SelectionContainer {
    Text(
        text,
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
private fun SpeedSection(status: SpatialAudioStatus?, measure: suspend (report: (SpatialSpeed) -> Unit) -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf(emptyList<SpatialSpeed>()) }
    var running by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf(false) }
    val text = lines.map { it.describe() }.joinToString("\n")
    DebugProbeSection(stringResource(AppR.string.debug_spatial_speed), trailing = { DebugProbeRunningIndicator(running) }) {
        DebugProbeAction(
            title = stringResource(if (running) AppR.string.debug_spatial_speed_running else AppR.string.debug_spatial_speed_start),
            icon = Icons.Outlined.Speed,
            enabled = !running,
            copiesResult = false,
            onClick = {
                running = true
                lines = emptyList()
                scope.launch {
                    try {
                        missing = !measure { lines = lines + it }
                    } finally {
                        running = false
                    }
                }
            }
        )
        if (missing) SpatialReport(stringResource(AppR.string.debug_spatial_speed_no_song))
        if (lines.isNotEmpty()) {
            SpatialReport(text)
            DebugProbeAction(stringResource(AppR.string.debug_usb_exclusive_copy_report), Icons.Outlined.ContentCopy, onClick = {
                copyReport(context, listOfNotNull(text, status?.system).joinToString("\n"))
            }, copiesResult = false)
        }
    }
}

@Composable
private fun SpatialSpeed.describe(): String {
    val name = when (step) {
        SpatialStep.DECODE -> stringResource(AppR.string.debug_spatial_step_decode)
        SpatialStep.FEATURES -> stringResource(AppR.string.debug_spatial_step_features)
        SpatialStep.PLACEMENT -> stringResource(AppR.string.debug_spatial_step_placement, threads)
    }
    val taken = seconds?.takeIf { it > 0 } ?: return stringResource(AppR.string.debug_spatial_step_failed, name)
    return stringResource(AppR.string.debug_spatial_step_result, name, String.format(Locale.ROOT, "%.2f", taken), (songSeconds / taken).toInt())
}

private fun copyReport(context: Context, report: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("NeriPlayer spatial audio", report))
}
