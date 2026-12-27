package moe.ouom.neriplayer.ui.component.playback.lan

import moe.ouom.neriplayer.ui.component.control.ClickableSurface
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.control.Button
import moe.ouom.neriplayer.ui.component.control.FilledTonalButton
import moe.ouom.neriplayer.ui.component.control.OutlinedButton
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.component.control.FilterChip
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.lan.*
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.playback.ListenTogetherPanel
import moe.ouom.neriplayer.ui.component.playback.ListenTogetherPageTransition
import moe.ouom.neriplayer.ui.component.playback.ListenTogetherTab
import moe.ouom.neriplayer.ui.component.playback.PlaybackSheetTextField
import moe.ouom.neriplayer.ui.theme.neriOutlinedButtonBorder
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

@Composable
internal fun LanRoomEntry(showDescription: Boolean = false) {
    val manager = remember { AppContainer.lanListenTogether }
    val state by manager.state.collectAsState()
    var show by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showDescription) {
            ListItem(modifier = Modifier.clickable { show = true }, headlineContent = { Text(stringResource(CoreR.string.lan_title)) },
                supportingContent = { Text(if (state.active) status(state) else stringResource(CoreR.string.lan_description)) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent))
        }
        LanRoomEntryActions(state.active,
            onCreate = { manager.host(Build.MODEL.take(24)); show = true },
            onJoin = { show = true }, onManage = { show = true })
    }
    if (show) LanSheet { show = false }
}

@Composable
internal fun LanRoomEntryActions(active: Boolean, onCreate: () -> Unit, onJoin: () -> Unit, onManage: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (active) {
            FilledTonalButton(onClick = onManage, modifier = Modifier.weight(1f)) { Text(stringResource(CoreR.string.lan_manage)) }
        } else {
            Button(onClick = onCreate, modifier = Modifier.weight(1f)) { Text(stringResource(CoreR.string.lan_create)) }
            OutlinedButton(border = neriOutlinedButtonBorder(), onClick = onJoin, modifier = Modifier.weight(1f)) { Text(stringResource(CoreR.string.lan_join_room)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanSheet(dismiss: () -> Unit) {
    DensityScaledModalBottomSheet(onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), sheetGesturesEnabled = false) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ListenTogetherPanel(initialTab = ListenTogetherTab.Lan, onDismiss = dismiss)
            Spacer(Modifier.height(12.dp))
        }
    }
}
@Composable
private fun JoinControls(manager: LanSessionManager, error: String?) {
    var name by rememberSaveable { mutableStateOf(Build.MODEL.take(24)) }
    var address by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf(false) }
    val nearby by manager.discovery.nearby.collectAsState()
    Text(stringResource(CoreR.string.lan_description), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    LanPanelCard {
        PlaybackSheetTextField(value = name, onValueChange = { name = it.take(24) },
            label = stringResource(CoreR.string.lan_name), modifier = Modifier.fillMaxWidth())
        Button(onClick = { manager.host(name) }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(CoreR.string.lan_host))
        }
    }
    LanPanelCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(CoreR.string.lan_nearby), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            IconButton(onClick = { refreshNearby(manager, error) }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(CoreR.string.action_refresh),
                    modifier = Modifier.size(20.dp))
            }
        }
        if (nearby.isEmpty()) Text(stringResource(CoreR.string.lan_empty),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        nearby.forEach { room ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(room.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val host = if (room.address.contains(':')) "[${room.address}]" else room.address
                    manager.join("$host:${room.port}", room.key, name)
                }) { Text(stringResource(CoreR.string.lan_join)) }
            }
        }
    }
    LanExpandableSection(stringResource(CoreR.string.lan_manual), stringResource(CoreR.string.lan_manual_hint),
        manual, { manual = !manual }) {
        PlaybackSheetTextField(value = address, onValueChange = { address = it },
            label = stringResource(CoreR.string.lan_address), placeholder = "192.168.1.2:39001",
            modifier = Modifier.fillMaxWidth())
        val canJoin = address.isNotBlank() && name.isNotBlank()
        OutlinedButton(onClick = { manager.join(address.trim(), null, name) }, enabled = canJoin,
            border = neriOutlinedButtonBorder(canJoin), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(CoreR.string.lan_join_room))
        }
    }
}

private fun refreshNearby(manager: LanSessionManager, error: String?) {
    // 上次寻找失败的提示随刷新作废，仍然失败会重新报出
    if (error == "DISCOVERY") manager.clearError()
    manager.discovery.stop()
    manager.discovery.discover { manager.reportError("DISCOVERY") }
}

@Composable
private fun RoomControls(manager: LanSessionManager, state: LanSessionState, onDeviceVolume: () -> Unit) {
    val room = state.room
    var permissionsExpanded by rememberSaveable(room?.id) { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable(room?.id) { mutableStateOf(false) }
    val preparing = state.pendingPlayback == true || state.preparing || room?.playback?.preparing == true
    val playPauseIntent = lanRoomPlayPauseIntent(state)
    val pauseRoom = playPauseIntent == "PAUSE"
    LanPanelCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(room?.name ?: stringResource(CoreR.string.lan_title), style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(status(state), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Surface(shape = NeriDesign.tokens.chipShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(stringResource(if (state.hosting) CoreR.string.lan_host_badge else CoreR.string.lan_guest_badge),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(room?.playback?.track?.name ?: stringResource(CoreR.string.lan_waiting_track),
                    style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                room?.playback?.track?.artist?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Text(when {
            preparing -> stringResource(CoreR.string.lan_waiting_devices)
            !state.synced || room == null -> status(state)
            else -> stringResource(if (room.playback.playing) CoreR.string.lan_room_playing else CoreR.string.lan_room_paused)
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.audioSuspended) Text(stringResource(CoreR.string.lan_audio_suspended),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (preparing) {
            room?.let { current ->
                Text(stringResource(CoreR.string.lan_output_ready_count,
                    current.members.count { it.outputReady }, current.members.size),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                val waiting = current.members.filterNot { it.outputReady }.joinToString("、") { it.name }
                if (waiting.isNotBlank()) Text(stringResource(CoreR.string.lan_waiting_for_members, waiting),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (state.totalBytes > 0) LinearProgressIndicator(
                progress = { (state.receivedBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { manager.requestPlayback(playPauseIntent, room?.playback?.track, 0.0) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                enabled = lanPlaybackControls(state).playPause || (state.synced && state.audioSuspended && room?.playback?.playing == true)) {
                if (state.pendingPlayback != null) CircularProgressIndicator(modifier = Modifier.size(20.dp),
                    color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                else Icon(if (pauseRoom) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, contentDescription = null,
                    modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (pauseRoom) CoreR.string.lan_pause else CoreR.string.lan_play))
            }
            OutlinedButton(onClick = manager::sync, enabled = state.synced,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp), border = neriOutlinedButtonBorder(state.synced),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(CoreR.string.lan_sync))
            }
        }
    }
    if (room != null) {
        ClickableSurface(onClick = onDeviceVolume, shape = NeriDesign.tokens.cardShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(CoreR.string.lan_member_devices, room.members.size), style = MaterialTheme.typography.titleSmall)
                    Text(room.members.joinToString(" · ") { it.name }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Outlined.ChevronRight, contentDescription = null)
            }
        }
        LanPanelCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(CoreR.string.lan_volume), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text("${(room.volume * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
            }
            val canChangeVolume = state.synced && (state.hosting || room.permissions.volume)
            LanGroupVolumeSlider(room.volume, enabled = canChangeVolume) { manager.setVolume(it) }
            Text(stringResource(if (canChangeVolume) CoreR.string.lan_volume_hint else CoreR.string.lan_volume_locked),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.hosting) LanExpandableSection(stringResource(CoreR.string.lan_permissions),
            stringResource(CoreR.string.lan_permissions_hint), permissionsExpanded, { permissionsExpanded = !permissionsExpanded }) {
            LanPermissionsRow(room.permissions, manager::setPermissions)
        }
    }
    LanExpandableSection(stringResource(CoreR.string.lan_advanced), stringResource(CoreR.string.lan_advanced_hint),
        advancedExpanded, { advancedExpanded = !advancedExpanded }) {
        LanNudgeControls(manager, state)
        HorizontalDivider()
        Text(stringResource(CoreR.string.lan_connection_details), style = MaterialTheme.typography.titleSmall)
        Text(status(state, showTiming = true), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.address.isNotBlank() && state.port > 0) {
            Text(stringResource(CoreR.string.lan_address), style = MaterialTheme.typography.labelMedium)
            SelectionContainer { Text("${state.address}:${state.port}", style = MaterialTheme.typography.bodyMedium) }
        }
        if (state.totalBytes > 0) Text(stringResource(CoreR.string.lan_transfer_progress,
            state.receivedBytes / 1024, state.totalBytes / 1024), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(CoreR.string.lan_limits), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    TextButton(onClick = { manager.leave() }, modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
        Text(stringResource(if (state.hosting) CoreR.string.lan_destroy else CoreR.string.lan_leave))
    }
}
@Composable
private fun LanNudgeControls(manager: LanSessionManager, state: LanSessionState) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(CoreR.string.lan_nudge), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        TextButton(onClick = { manager.nudge(-manager.state.value.nudgeMs) }) { Text(stringResource(CoreR.string.lan_reset)) }
    }
    Text(stringResource(CoreR.string.lan_nudge_value, state.nudgeMs), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(CoreR.string.lan_nudge_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    listOf(listOf(-100, -50, -10), listOf(10, 50, 100)).forEach { steps ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            steps.forEach { delta ->
                FilledTonalButton(onClick = { manager.nudge(delta) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) {
                    Text(stringResource(CoreR.string.lan_nudge_step, if (delta > 0) "+$delta" else "$delta"))
                }
            }
        }
    }
}
@Composable
internal fun LanPermissionsRow(permissions: LanPermissions, change: (LanPermissions) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        LanPermissionChip(permissions.playPause, stringResource(CoreR.string.lan_permission_play_short)) {
            change(permissions.copy(playPause = !permissions.playPause))
        }
        LanPermissionChip(permissions.seek, stringResource(CoreR.string.lan_permission_seek_short)) {
            change(permissions.copy(seek = !permissions.seek))
        }
        LanPermissionChip(permissions.volume, stringResource(CoreR.string.lan_permission_volume_short)) {
            change(permissions.copy(volume = !permissions.volume))
        }
    }
}

@Composable
private fun LanPermissionChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        leadingIcon = if (selected) {
            { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
        } else null
    )
}

@Composable
private fun LanDeviceVolumes(manager: LanSessionManager, state: LanSessionState) {
    val room = state.room ?: return
    Text(stringResource(CoreR.string.lan_device_volume_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    room.members.forEach { member ->
        key(member.id) {
            val editable by rememberUpdatedState(
                member.id == state.selfId || state.synced &&
                    (state.hosting || room.permissions.allowsMemberDeviceVolume(state.selfId, member))
            )
            LanPanelCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (member.id == state.selfId) Icons.AutoMirrored.Outlined.VolumeUp else Icons.Outlined.Person,
                        contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(member.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val role = stringResource(if (member.host) CoreR.string.lan_host_badge else CoreR.string.lan_guest_badge)
                        Text(if (member.id == state.selfId) "$role · ${stringResource(CoreR.string.lan_you_badge)}" else role,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("${(member.volume * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
                }
                LanGroupVolumeSlider(member.volume, enabled = editable) {
                    if (editable) manager.setVolume(it, member.id)
                }
                if (!editable) Text(stringResource(CoreR.string.lan_volume_read_only),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
@Composable
private fun status(state: LanSessionState, showTiming: Boolean = false): String = when (state.phase) {
    "CONNECTED" -> if (showTiming) stringResource(CoreR.string.lan_connected, state.rttMs.toInt())
        else stringResource(CoreR.string.lan_connection_ready)
    "SYNCING" -> stringResource(CoreR.string.lan_syncing)
    "RECONNECTING" -> stringResource(CoreR.string.lan_reconnecting)
    else -> stringResource(CoreR.string.lan_connecting)
}

@Composable
private fun LanPanelCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = NeriDesign.tokens.cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun LanExpandableSection(title: String, summary: String, expanded: Boolean, toggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    val expansionState = stringResource(if (expanded) CoreR.string.lan_expanded else CoreR.string.lan_collapsed)
    Surface(modifier = Modifier.fillMaxWidth(), shape = NeriDesign.tokens.cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Row(Modifier.fillMaxWidth().semantics { stateDescription = expansionState }
                .clickable(role = Role.Button, onClick = toggle).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
            }
            AnimatedVisibility(visible = expanded,
                enter = expandVertically(tween(320, easing = NeriMotion.SmoothInOut), expandFrom = Alignment.Top) + fadeIn(tween(240)),
                exit = shrinkVertically(tween(240, easing = NeriMotion.SmoothInOut), shrinkTowards = Alignment.Top) + fadeOut(tween(160))) {
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }
}

@Composable
internal fun LanRoomPanel(onDismiss: (() -> Unit)? = null) {
    val manager = remember { AppContainer.lanListenTogether }
    val state by manager.state.collectAsState()
    DisposableEffect(manager) {
        manager.discovery.discover { manager.reportError("DISCOVERY") }
        onDispose { manager.discovery.stop() }
    }
    LanRoomPanelContent(manager, state, onDismiss)
}

@Composable
internal fun LanRoomPanelContent(manager: LanSessionManager, state: LanSessionState, dismiss: (() -> Unit)? = null) {
    var deviceVolumes by rememberSaveable(state.room?.id) { mutableStateOf(false) }
    BackHandler(enabled = deviceVolumes) { deviceVolumes = false }
    ListenTogetherPageTransition(showDetails = deviceVolumes) { showDevices ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (showDevices) IconButton(onClick = { deviceVolumes = false }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(CoreR.string.lan_back_room))
                }
                Text(stringResource(if (showDevices) CoreR.string.lan_device_volume else CoreR.string.lan_title),
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (dismiss != null) IconButton(onClick = dismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(CoreR.string.lan_close))
                }
            }
            state.error?.let {
                Surface(shape = NeriDesign.tokens.cardShape, color = MaterialTheme.colorScheme.errorContainer) {
                    Text(stringResource(moe.ouom.neriplayer.ui.feedback.lanErrorText(it)), modifier = Modifier.fillMaxWidth().padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            if (showDevices) LanDeviceVolumes(manager, state)
            else if (state.active) RoomControls(manager, state) { deviceVolumes = true }
            else {
                JoinControls(manager, state.error)
            }
        }
    }
}
