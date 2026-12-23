package moe.ouom.neriplayer.ui.screen.debug

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.ltw.validation.format
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SettingsEthernet
import androidx.compose.material.icons.outlined.StopCircle
import moe.ouom.neriplayer.ui.component.control.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.control.OutlinedButton
import moe.ouom.neriplayer.ui.component.control.OutlinedTextField
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.activity.listenTogetherDisplayMessage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.listentogether.ListenTogetherPreferences
import moe.ouom.neriplayer.data.ltw.ListenTogetherSessionManager
import moe.ouom.neriplayer.data.ltw.invite.buildListenTogetherInviteUri
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.data.ltw.invite.parseListenTogetherInvite
import moe.ouom.neriplayer.data.ltw.invite.resolveListenTogetherBaseUrl
import moe.ouom.neriplayer.data.ltw.invite.resolveListenTogetherInviteJoinBaseUrl
import moe.ouom.neriplayer.data.model.config.ListenTogetherConfigSnapshot
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherConnectionState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomSettings
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.core.player.ltw.indexOfTrack
import moe.ouom.neriplayer.data.ltw.validation.normalizeListenTogetherRoomId
import moe.ouom.neriplayer.data.ltw.validation.sanitizeListenTogetherJoinSecretOrNull
import moe.ouom.neriplayer.data.ltw.validation.validateListenTogetherNickname
import moe.ouom.neriplayer.data.ltw.validation.validateListenTogetherRoomCreation
import moe.ouom.neriplayer.data.ltw.validation.validateListenTogetherUserUuid
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.i18n.describeFailure
import moe.ouom.neriplayer.ui.component.playback.PlaybackSheetTextField
import moe.ouom.neriplayer.ui.theme.NeriDesign

@Composable
fun ListenTogetherDebugScreen() {
    val miniH = LocalMiniPlayerHeight.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .padding(bottom = miniH),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(CoreCommonR.string.listen_together_title),
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            text = stringResource(CoreCommonR.string.listen_together_debug_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ListenTogetherRoomPanel(showBaseUrlEditor = true, showAdvancedDebug = true)
    }
}

@Composable
fun ListenTogetherRoomPanel(
    modifier: Modifier = Modifier,
    showBaseUrlEditor: Boolean = false,
    showAdvancedDebug: Boolean = false
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val activity = rememberListenTogetherHostActivity()
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()
    val sessionManager = remember { AppContainer.listenTogetherSessionManager }
    val preferences = remember { AppContainer.listenTogetherPreferences }
    val sessionState by sessionManager.sessionState.collectAsState()
    val roomState by sessionManager.roomState.collectAsState()
    val savedConfig by preferences.snapshotFlow.collectAsState(initial = null)
    val savedRoomSettings = savedConfig?.toRoomSettings()
    val savedUserUuid by preferences.userUuidFlow.collectAsState(initial = "")
    val savedNickname by preferences.nicknameFlow.collectAsState(initial = "")
    val currentQueue by PlayerManager.currentQueueFlow.collectAsState()
    val currentSong by PlayerManager.currentSongFlow.collectAsState()
    val isPlaying by PlayerManager.isPlayingFlow.collectAsState()
    val positionMs by PlayerManager.playbackPositionFlow.collectAsStateWithLifecycle()

    var baseUrl by rememberSaveable { mutableStateOf("") }
    var roomIdInput by rememberSaveable { mutableStateOf("") }
    var userUuid by rememberSaveable { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf("") }
    // 读到保存过的设置之前为空，这时不能创建或加入房间，否则初始值会盖掉保存过的权限和服务器
    var roomSettingsDraft by remember { mutableStateOf<ListenTogetherRoomSettings?>(null) }
    var runningActionResId by remember { mutableStateOf<Int?>(null) }
    var showSessionDetails by rememberSaveable { mutableStateOf(false) }
    var showTrackPayload by rememberSaveable { mutableStateOf(false) }
    var showMemberDetails by rememberSaveable { mutableStateOf(false) }

    val isInRoom = !sessionState.roomId.isNullOrBlank()
    val role = resolveListenTogetherRole(sessionState.userUuid, sessionState.role, roomState)
    val isController = role == "controller"
    val effectiveBaseUrl = resolveListenTogetherBaseUrl(baseUrl)
    val tokenPreview = remember(sessionState.token) { sessionState.token.maskedTokenPreview() }
    var pendingRoomSettings by rememberPendingRoomSettings(sessionState.roomId, roomState?.settings)
    val roomSettings = pendingRoomSettings ?: roomState?.settings ?: roomSettingsDraft ?: ListenTogetherRoomSettings()
    val currentSongIndex = currentQueue.indexOfTrack(currentSong)
    val roomCreationError = validateListenTogetherRoomCreation(
        queue = currentQueue,
        currentIndex = currentSongIndex,
        currentSong = currentSong,
        songMapper = PlayerListenTogetherSongMapper
    )
    fun showMessage(message: String) {
        AppFeedback.showToast(context = context, message = message)
    }
    fun changeRoomSettings(updated: ListenTogetherRoomSettings) {
        val scope = activity?.lifecycleScope
            ?: return showMessage(composeResources.getString(CoreCommonR.string.listen_together_action_unavailable))
        val hosting = isInRoom && isController
        roomSettingsDraft = updated
        if (hosting) pendingRoomSettings = updated
        scope.launch {
            runCatching {
                runCatchingNonCancellation { persistRoomSettings(preferences, updated) }
                    .onFailure {
                        if (pendingRoomSettings == updated) pendingRoomSettings = null
                        if (roomSettingsDraft == updated) roomSettingsDraft = savedRoomSettings
                    }
                    .getOrThrow()
                if (hosting) {
                    val result = sessionManager.updateRoomSettings(updated)
                    check(result.ok) {
                        result.error ?: composeResources.getString(CoreCommonR.string.listen_together_debug_ws_unavailable)
                    }
                }
            }.rethrowCancellation().logFailure("ListenTogetherRoom") { "Update room settings failed: hosting=$hosting" }.onFailure {
                // 已经提交的先不撤回：连接断开时会改走 HTTP 补发，真没改成的话到时间会自己变回去
                showMessage(it.message ?: it.javaClass.simpleName)
            }
        }
    }
    val roomBaseUrl = sessionState.roomBaseUrl(effectiveBaseUrl)
    val inviteUri = remember(
        sessionState.roomId,
        sessionState.nickname,
        sessionState.joinSecret,
        roomBaseUrl
    ) {
        sessionState.roomId?.let { roomId ->
            sanitizeListenTogetherJoinSecretOrNull(sessionState.joinSecret)?.let { joinSecret ->
                buildListenTogetherInviteUri(
                    roomId = roomId,
                    inviterNickname = sessionState.nickname,
                    baseUrl = roomBaseUrl,
                    joinSecret = joinSecret,
                    inviteScheme = BuildConfig.LISTEN_TOGETHER_INVITE_SCHEME,
                    formatValidationError = { it.format(context) }
                )
            }
        }
    }

    LaunchedEffect(savedConfig?.workerBaseUrlInput) { savedConfig?.let { baseUrl = it.workerBaseUrlInput } }
    LaunchedEffect(savedUserUuid, isInRoom) {
        if (!isInRoom) {
            userUuid = savedUserUuid.ifBlank { createIdentity(preferences::getOrCreateUserUuid) }
        }
    }
    LaunchedEffect(savedNickname) {
        if (nickname.isBlank()) {
            val initial = savedNickname.ifBlank { createIdentity(preferences::getOrCreateNickname) }
            // 等待重试期间可能已经自己填了一个
            if (nickname.isBlank()) nickname = initial
        }
    }
    LaunchedEffect(sessionState.roomId) { sessionState.roomId?.let { roomIdInput = it } }
    LaunchedEffect(savedRoomSettings, isInRoom) { if (!isInRoom) roomSettingsDraft = savedRoomSettings }
    LaunchedEffect(roomState?.settings, isController) {
        if (isController && roomState != null) roomSettingsDraft = roomSettings
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = if (NeriDesign.isClean) NeriDesign.tokens.groupShape else CardDefaults.shape,
        colors = CardDefaults.cardColors(
            containerColor = if (NeriDesign.isClean) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                else MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
        )
    ) {
        if (showAdvancedDebug) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DebugHeader(
                    connectionState = sessionState.connectionState,
                    role = role,
                    roomStatus = roomState?.roomStatus,
                    roomVersion = roomState?.version,
                    roomId = sessionState.roomId
                )
                if (showBaseUrlEditor) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(CoreCommonR.string.listen_together_worker_base_url)) },
                        singleLine = true
                    )
                }
                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it.trim().take(24) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(CoreCommonR.string.listen_together_nickname)) },
                    singleLine = true
                )
                if (isInRoom) {
                    OutlinedTextField(
                        value = roomIdInput,
                        onValueChange = {},
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(CoreCommonR.string.listen_together_room_id)) },
                        singleLine = true,
                        readOnly = true
                    )
                }
                runningActionResId?.let { resId ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(stringResource(resId), style = MaterialTheme.typography.bodySmall)
                    }
                }
                validateListenTogetherNickname(nickname)?.let { ErrorText(it) }
                if (!isInRoom) {
                    roomCreationError?.let { ErrorText(it) }
                }
                QuickActionSection(
                    activity = activity,
                    sessionState = sessionState,
                    effectiveBaseUrl = effectiveBaseUrl,
                    clipboard = clipboard,
                    clipboardScope = clipboardScope,
                    onRunningActionChange = { runningActionResId = it },
                    onShowMessage = ::showMessage
                )
                if (!isInRoom) {
                    RoomActions(
                        runningActionResId = runningActionResId,
                        currentQueue = currentQueue,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        activity = activity,
                        userUuid = userUuid,
                        nickname = nickname,
                        baseUrlInput = baseUrl,
                        effectiveBaseUrl = effectiveBaseUrl,
                        roomSettings = roomSettingsDraft,
                        sessionState = sessionState,
                        preferences = preferences,
                        sessionManager = sessionManager,
                        onRunningActionChange = { runningActionResId = it },
                        onShowMessage = ::showMessage
                    )
                } else {
                    ConnectedActions(
                        runningActionResId = runningActionResId,
                        effectiveBaseUrl = effectiveBaseUrl,
                        nickname = nickname,
                        roomIdInput = roomIdInput,
                        sessionState = sessionState,
                        sessionManager = sessionManager,
                        preferences = preferences,
                        activity = activity,
                        onRunningActionChange = { runningActionResId = it },
                        onShowMessage = ::showMessage
                    )
                }
                if (isController) {
                    InviteCopyActions(
                        sessionState = sessionState,
                        inviteUri = inviteUri,
                        clipboard = clipboard,
                        clipboardScope = clipboardScope,
                        onShowMessage = ::showMessage
                    )
                }
                if (isController || !isInRoom) {
                    HorizontalDivider()
                    SettingsSection(
                        settings = if (isInRoom) roomSettings else roomSettingsDraft ?: ListenTogetherRoomSettings(),
                        enabled = runningActionResId == null && savedConfig != null && (!isInRoom || isController),
                        onSettingsChange = ::changeRoomSettings
                    )
                }
                HorizontalDivider()
                StatusSection(
                    sessionState = sessionState,
                    roomState = roomState,
                    role = role,
                    fallbackTrackName = currentSong?.name,
                    isPlaying = isPlaying,
                    effectiveBaseUrl = effectiveBaseUrl,
                    tokenPreview = tokenPreview,
                    expanded = showSessionDetails,
                    onToggleExpanded = { showSessionDetails = !showSessionDetails }
                )
                TrackDebugSection(
                    track = roomState?.track,
                    fallbackTrackName = currentSong?.name,
                    expanded = showTrackPayload,
                    onToggleExpanded = { showTrackPayload = !showTrackPayload }
                )
                MemberSection(
                    members = roomState?.members?.sortedBy { it.joinedAt }.orEmpty(),
                    expanded = showMemberDetails,
                    onToggleExpanded = { showMemberDetails = !showMemberDetails }
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (showBaseUrlEditor) {
                    PlaybackSheetTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        label = stringResource(CoreCommonR.string.listen_together_worker_base_url)
                    )
                }
                PlaybackSheetTextField(
                    value = nickname,
                    onValueChange = { nickname = it.trim().take(24) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    label = stringResource(CoreCommonR.string.listen_together_nickname)
                )
                if (isInRoom) {
                    PlaybackSheetTextField(
                        value = roomIdInput,
                        onValueChange = {},
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        label = stringResource(CoreCommonR.string.listen_together_room_id),
                        readOnly = true
                    )
                }
                runningActionResId?.let { resId ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(stringResource(resId), style = MaterialTheme.typography.bodySmall)
                    }
                }
                validateListenTogetherNickname(nickname)?.let { SimpleErrorText(it) }
                if (!isInRoom) {
                    roomCreationError?.let { SimpleErrorText(it) }
                }
                if (!isInRoom) {
                    RoomActions(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        runningActionResId = runningActionResId,
                        currentQueue = currentQueue,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        activity = activity,
                        userUuid = userUuid,
                        nickname = nickname,
                        baseUrlInput = baseUrl,
                        effectiveBaseUrl = effectiveBaseUrl,
                        roomSettings = roomSettingsDraft,
                        sessionState = sessionState,
                        preferences = preferences,
                        sessionManager = sessionManager,
                        onRunningActionChange = { runningActionResId = it },
                        onShowMessage = ::showMessage
                    )
                }
                if (isInRoom) {
                    ConnectedActions(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        runningActionResId = runningActionResId,
                        effectiveBaseUrl = effectiveBaseUrl,
                        nickname = nickname,
                        roomIdInput = roomIdInput,
                        sessionState = sessionState,
                        sessionManager = sessionManager,
                        preferences = preferences,
                        activity = activity,
                        onRunningActionChange = { runningActionResId = it },
                        onShowMessage = ::showMessage
                    )
                }
                if (isController) {
                    InviteCopyActions(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        sessionState = sessionState,
                        inviteUri = inviteUri,
                        clipboard = clipboard,
                        clipboardScope = clipboardScope,
                        onShowMessage = ::showMessage
                    )
                }
                if (isController || !isInRoom) {
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                    SettingsSection(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        settings = if (isInRoom) roomSettings else roomSettingsDraft ?: ListenTogetherRoomSettings(),
                        enabled = runningActionResId == null && savedConfig != null && (!isInRoom || isController),
                        onSettingsChange = ::changeRoomSettings
                    )
                }
                SimpleStatusSection(sessionState, roomState, role, currentSong?.name, isPlaying)
                SimpleMemberSection(roomState?.members?.sortedBy { it.joinedAt }.orEmpty())
            }
        }
    }
}

@Composable
internal fun DebugHeader(
    connectionState: ListenTogetherConnectionState,
    role: String?,
    roomStatus: String?,
    roomVersion: Long?,
    roomId: String?
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DebugChip(stringResource(connectionState.labelResId()))
        DebugChip(stringResource(roleLabelResId(role)))
        DebugChip(stringResource(roomStatusLabelResId(roomStatus)))
        roomId?.takeIf { it.isNotBlank() }?.let { DebugChip("#$it") }
        DebugChip("v${roomVersion ?: -1}")
    }
}

@Composable
private fun QuickActionSection(
    activity: ComponentActivity?,
    sessionState: ListenTogetherSessionState,
    effectiveBaseUrl: String,
    clipboard: Clipboard,
    clipboardScope: CoroutineScope,
    onRunningActionChange: (Int?) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val composeResources = LocalResources.current
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            onClick = {
                activity?.lifecycleScope?.launch {
                    onRunningActionChange(CoreCommonR.string.settings_listen_together_server_testing)
                    runCatching {
                        val result = AppContainer.listenTogetherApi.testServerAvailability(effectiveBaseUrl)
                        val detail = if (result.ok) {
                            composeResources.getString(CoreCommonR.string.listen_together_debug_probe_reachable)
                        } else {
                            result.message
                        }
                        onShowMessage(
                            composeResources.getString(
                                CoreCommonR.string.listen_together_debug_probe_result,
                                detail
                            )
                        )
                    }.rethrowCancellation().onFailure {
                        onShowMessage(it.message ?: it.javaClass.simpleName)
                    }
                    onRunningActionChange(null)
                }
            }
        ) {
            Icon(Icons.Outlined.NetworkCheck, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_debug_probe))
        }
        OutlinedButton(
            onClick = {
                val sent = AppContainer.listenTogetherSessionManager.sendPing()
                onShowMessage(
                    composeResources.getString(
                        if (sent) {
                            CoreCommonR.string.listen_together_debug_ping_sent
                        } else {
                            CoreCommonR.string.listen_together_debug_ping_failed
                        }
                    )
                )
            },
            enabled = sessionState.connectionState == ListenTogetherConnectionState.CONNECTED
        ) {
            Icon(Icons.Outlined.SettingsEthernet, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_debug_ping))
        }
        OutlinedButton(
            onClick = { AppContainer.listenTogetherSessionManager.connectWebSocket() },
            enabled = !sessionState.wsUrl.isNullOrBlank()
        ) {
            Icon(Icons.Outlined.Refresh, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_debug_reconnect_ws))
        }
        OutlinedButton(
            onClick = { AppContainer.listenTogetherSessionManager.disconnectWebSocket() },
            enabled = sessionState.connectionState != ListenTogetherConnectionState.DISCONNECTED
        ) {
            Icon(Icons.Outlined.StopCircle, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_debug_disconnect_ws))
        }
        OutlinedButton(
            onClick = {
                sessionState.wsUrl?.let {
                    clipboard.copyText(clipboardScope, it)
                    onShowMessage(
                        composeResources.getString(CoreCommonR.string.listen_together_debug_ws_url_copied)
                    )
                }
            },
            enabled = !sessionState.wsUrl.isNullOrBlank()
        ) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_debug_copy_ws_url))
        }
    }
}

@Composable
internal fun RoomActions(
    modifier: Modifier = Modifier,
    runningActionResId: Int?,
    currentQueue: List<SongItem>,
    currentSong: SongItem?,
    isPlaying: Boolean,
    positionMs: Long,
    activity: ComponentActivity?,
    userUuid: String,
    nickname: String,
    baseUrlInput: String,
    effectiveBaseUrl: String,
    roomSettings: ListenTogetherRoomSettings?,
    sessionState: ListenTogetherSessionState,
    preferences: ListenTogetherPreferences,
    sessionManager: ListenTogetherSessionManager,
    onRunningActionChange: (Int?) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val clipboard = LocalClipboard.current
    val userUuidError = validateListenTogetherUserUuid(userUuid)
    val nicknameError = validateListenTogetherNickname(nickname)
    val currentIndex = currentQueue.indexOfTrack(currentSong)
    val roomCreationError = validateListenTogetherRoomCreation(
        queue = currentQueue,
        currentIndex = currentIndex,
        currentSong = currentSong,
        songMapper = PlayerListenTogetherSongMapper
    )

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = {
                if (roomSettings == null) return@Button
                activity?.lifecycleScope?.launch {
                    onRunningActionChange(CoreCommonR.string.listen_together_creating_room)
                    runCatching {
                        preferences.requireConfirmedServer(baseUrlInput)
                        persistSettings(preferences, baseUrlInput, effectiveBaseUrl, userUuid, nickname, roomSettings)
                        sessionManager.createRoom(
                            baseUrl = effectiveBaseUrl,
                            userUuid = userUuid,
                            nickname = nickname,
                            queue = currentQueue,
                            currentIndex = currentIndex,
                            positionMs = positionMs,
                            isPlaying = isPlaying,
                            roomSettings = roomSettings,
                            currentSong = currentSong
                        )
                        sessionManager.connectWebSocket()
                    }.rethrowCancellation().logFailure("ListenTogetherRoom") { "Create room failed: queue=${currentQueue.size}" }.onFailure {
                        onShowMessage(context.listenTogetherDisplayMessage(composeResources.describeFailure(it)))
                    }
                    onRunningActionChange(null)
                } ?: onShowMessage(
                    composeResources.getString(CoreCommonR.string.listen_together_action_unavailable)
                )
            },
            enabled = runningActionResId == null &&
                roomSettings != null &&
                currentQueue.isNotEmpty() &&
                userUuidError == null &&
                nicknameError == null &&
                roomCreationError == null,
            modifier = Modifier.weight(1f)
        ) {
            Icon(Icons.Outlined.PlayArrow, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_create_and_connect))
        }
        Button(
            onClick = {
                if (roomSettings == null) return@Button
                activity?.lifecycleScope?.launch {
                    val invite = parseListenTogetherInvite(
                        clipboard.getClipEntry()
                            ?.clipData
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.toString()
                    )
                    if (invite == null) {
                        onShowMessage(
                            composeResources.getString(
                                CoreCommonR.string.listen_together_clipboard_invite_missing
                            )
                        )
                        return@launch
                    }
                    val joinUserUuid = userUuid.takeIf {
                        validateListenTogetherUserUuid(it) == null
                    } ?: preferences.getOrCreateUserUuid()
                    val joinNickname = nickname.takeIf {
                        validateListenTogetherNickname(it) == null
                    } ?: preferences.getOrCreateNickname()
                    onRunningActionChange(CoreCommonR.string.listen_together_joining_room)
                    runCatching {
                        val targetRoomId = invite.roomId
                        val currentRoomId = sessionState.roomId?.let(::normalizeListenTogetherRoomId)
                        if (currentRoomId != null && currentRoomId == targetRoomId) {
                            onShowMessage(
                                composeResources.getString(
                                    CoreCommonR.string.listen_together_same_room_join_ignored,
                                    targetRoomId
                                )
                            )
                            return@runCatching
                        }
                        preferences.requireConfirmedServer(invite.baseUrl, baseUrlInput)
                        persistSettings(
                            preferences,
                            baseUrlInput,
                            effectiveBaseUrl,
                            joinUserUuid,
                            joinNickname,
                            roomSettings
                        )
                        sessionManager.joinRoom(
                            baseUrl = resolveListenTogetherInviteJoinBaseUrl(
                                invite = invite,
                                savedBaseUrlInput = baseUrlInput,
                                savedBaseUrl = effectiveBaseUrl
                            ),
                            roomId = targetRoomId,
                            userUuid = joinUserUuid,
                            nickname = joinNickname,
                            joinSecret = invite.joinSecret
                        )
                        sessionManager.connectWebSocket()
                    }.rethrowCancellation().logFailure("ListenTogetherRoom") { "Join room from clipboard failed" }.onFailure {
                        onShowMessage(context.listenTogetherDisplayMessage(composeResources.describeFailure(it)))
                    }
                    onRunningActionChange(null)
                } ?: onShowMessage(
                    composeResources.getString(CoreCommonR.string.listen_together_action_unavailable)
                )
            },
            enabled = runningActionResId == null &&
                roomSettings != null &&
                (userUuid.isBlank() || userUuidError == null) &&
                (nickname.isBlank() || nicknameError == null),
            modifier = Modifier.weight(1f)
        ) {
            Icon(Icons.Outlined.Link, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_join_and_connect))
        }
    }
}

@Composable
private fun InviteCopyActions(
    modifier: Modifier = Modifier,
    sessionState: ListenTogetherSessionState,
    inviteUri: String?,
    clipboard: Clipboard,
    clipboardScope: CoroutineScope,
    onShowMessage: (String) -> Unit
) {
    val composeResources = LocalResources.current

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TextButton(
            onClick = {
                val roomId = sessionState.roomId ?: return@TextButton
                val inviteText = buildString {
                    append(
                        composeResources.getString(
                            CoreCommonR.string.listen_together_invite_share_text,
                            sessionState.nickname ?: composeResources.getString(CoreCommonR.string.listen_together_title),
                            roomId
                        )
                    )
                    inviteUri?.let {
                        append("\n")
                        append(it)
                    }
                }
                clipboard.copyText(clipboardScope, inviteText)
                onShowMessage(composeResources.getString(CoreCommonR.string.listen_together_invite_copied))
            },
            enabled = inviteUri != null
        ) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_copy_invite))
        }
    }
}

@Composable
private fun ConnectedActions(
    modifier: Modifier = Modifier,
    runningActionResId: Int?,
    effectiveBaseUrl: String,
    nickname: String,
    roomIdInput: String,
    sessionState: ListenTogetherSessionState,
    sessionManager: ListenTogetherSessionManager,
    preferences: ListenTogetherPreferences,
    activity: ComponentActivity?,
    onRunningActionChange: (Int?) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val composeResources = LocalResources.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = {
                activity?.lifecycleScope?.launch {
                    val roomId = sessionState.roomId ?: roomIdInput
                    if (roomId.isBlank()) return@launch
                    onRunningActionChange(CoreCommonR.string.listen_together_refreshing_room_state)
                    runCatching {
                        preferences.setNickname(nickname)
                        sessionManager.refreshRoomState(sessionState.roomBaseUrl(effectiveBaseUrl), roomId)
                    }.rethrowCancellation().logFailure("ListenTogetherRoom") { "Refresh room state failed" }.onFailure {
                        onShowMessage(it.message ?: it.javaClass.simpleName)
                    }
                    onRunningActionChange(null)
                } ?: onShowMessage(
                    composeResources.getString(CoreCommonR.string.listen_together_action_unavailable)
                )
            },
            enabled = runningActionResId == null,
            modifier = Modifier.weight(1f)
        ) {
            Icon(Icons.Outlined.Refresh, contentDescription = null)
            Text(stringResource(CoreCommonR.string.action_refresh))
        }
        Button(
            onClick = { sessionManager.leaveRoom() },
            enabled = sessionState.connectionState != ListenTogetherConnectionState.CONNECTING,
            modifier = Modifier.weight(1f)
        ) {
            Icon(Icons.Outlined.StopCircle, contentDescription = null)
            Text(stringResource(CoreCommonR.string.listen_together_leave_room))
        }
    }
}

internal fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

@Composable
internal fun rememberListenTogetherHostActivity(): ComponentActivity? {
    val hostActivity = LocalActivity.current
    val context = LocalContext.current
    return remember(hostActivity, context) {
        // 应用语言 Context 由 createConfigurationContext 生成且会被 Sheet 窗口沿用，无法从包装链回溯到宿主
        hostActivity as? ComponentActivity ?: context.findComponentActivity()
    }
}

private fun Clipboard.copyText(
    scope: CoroutineScope?,
    text: String
) {
    scope?.launch {
        setClipEntry(ClipEntry(ClipData.newPlainText("text", text)))
    }
}

@Composable
fun ListenTogetherDebugPanel(modifier: Modifier = Modifier) {
    ListenTogetherRoomPanel(modifier = modifier, showBaseUrlEditor = true, showAdvancedDebug = true)
}

private fun ListenTogetherConfigSnapshot.toRoomSettings() =
    ListenTogetherRoomSettings(allowMemberControl, autoPauseOnMemberChange, shareAudioLinks)

/** 通过邀请进的房间可能在别人的服务器上，刷新和分享都要用房间自己的地址 */
internal fun ListenTogetherSessionState.roomBaseUrl(savedBaseUrl: String): String =
    baseUrl?.takeIf { roomId != null && it.isNotBlank() } ?: savedBaseUrl

/** 存储写满时先提示一次，再隔一会儿重试：没有身份不能建房或加入，腾出空间后不必重开面板 */
internal suspend fun createIdentity(create: suspend () -> String): String {
    var attempt = runCatchingNonCancellation(create)
        .logFailure("ListenTogetherRoom") { "Create local identity failed" }
        .onFailure { ExceptionHandler.containStorageFailure("ListenTogetherRoom", it) }
    while (attempt.isFailure) {
        delay(IDENTITY_RETRY_INTERVAL)
        attempt = runCatchingNonCancellation(create)
    }
    return attempt.getOrThrow()
}

/**
 * 房主刚改、服务器还没有回传的房间设置
 *
 * 回传之前房间里还是旧设置，连着改两项时，后一次要接着前一次改，否则会把前一次改回去
 */
@Composable
internal fun rememberPendingRoomSettings(
    roomId: String?,
    confirmed: ListenTogetherRoomSettings?
): MutableState<ListenTogetherRoomSettings?> {
    val pending = remember(roomId) { mutableStateOf<ListenTogetherRoomSettings?>(null) }
    LaunchedEffect(pending.value, confirmed) {
        val waiting = pending.value ?: return@LaunchedEffect
        // 服务器没有照办的话，过一会儿改回房间里真正的设置
        if (waiting != confirmed) delay(ROOM_SETTINGS_CONFIRM_TIMEOUT)
        pending.value = null
    }
    return pending
}

/** 补发时连接最多等 8 秒、读取最多等 20 秒 */
private val ROOM_SETTINGS_CONFIRM_TIMEOUT = 30.seconds
private val IDENTITY_RETRY_INTERVAL = 5.seconds

/** 页面关闭时协程被取消，不是操作失败，不该弹提示 */
private fun <T> Result<T>.rethrowCancellation(): Result<T> = onFailure { if (it is CancellationException) throw it }

private suspend fun persistSettings(
    preferences: ListenTogetherPreferences,
    baseUrlInput: String,
    baseUrl: String,
    userUuid: String,
    nickname: String,
    settings: ListenTogetherRoomSettings
) {
    preferences.setWorkerBaseUrl(baseUrl)
    preferences.setWorkerBaseUrlInput(baseUrlInput)
    preferences.setUserUuid(userUuid)
    preferences.setNickname(nickname)
    persistRoomSettings(preferences, settings)
}

/** 只改房间权限时不碰身份和服务器：在房间里重新打开面板，这几个输入框还没有填上保存过的值 */
internal suspend fun persistRoomSettings(preferences: ListenTogetherPreferences, settings: ListenTogetherRoomSettings) {
    preferences.setAllowMemberControl(settings.allowMemberControl)
    preferences.setAutoPauseOnMemberChange(settings.autoPauseOnMemberChange)
    preferences.setShareAudioLinks(settings.shareAudioLinks)
}
