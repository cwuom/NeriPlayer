package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportNotice
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportPreview
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSession
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportStage
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportViewModel

/** 匹配中和核对结果是同一页，切换时不该有转场 */
private enum class ImportPage {
    INPUT,
    RESOLVING,
    REVIEW,

    /** 写入和完成也是同一页，封面叠从进度一直留到结果 */
    FINISH
}

private fun PlaylistImportStage.page(): ImportPage = when (this) {
    PlaylistImportStage.INPUT -> ImportPage.INPUT
    PlaylistImportStage.RESOLVING -> ImportPage.RESOLVING
    PlaylistImportStage.MATCHING, PlaylistImportStage.REVIEW -> ImportPage.REVIEW
    PlaylistImportStage.IMPORTING, PlaylistImportStage.DONE -> ImportPage.FINISH
}

@Composable
internal fun PlaylistImportScreen(
    onBack: () -> Unit,
    onOpenPlaylist: (playlistId: Long) -> Unit
) {
    val viewModel: PlaylistImportViewModel = viewModel()
    val session = viewModel.session
    val preview = viewModel.preview
    val state by session.state.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    var confirmLeave by remember { mutableStateOf(false) }
    var candidateRowIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(session) {
        merge(session.notices, preview.notices).collect { notice ->
            snackbarHostState.showNeriSnackbar(resources.getString(notice.messageRes()))
        }
    }
    // 试听没有通知栏控制，切到后台就停
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { preview.stop() }
    val leave: () -> Unit = {
        when (state.stage) {
            PlaylistImportStage.INPUT, PlaylistImportStage.DONE -> onBack()
            PlaylistImportStage.RESOLVING -> session.backToInput()
            PlaylistImportStage.MATCHING, PlaylistImportStage.REVIEW -> confirmLeave = true
            PlaylistImportStage.IMPORTING -> session.cancelImport()
        }
    }
    BackHandler(enabled = state.stage != PlaylistImportStage.INPUT && state.stage != PlaylistImportStage.DONE) {
        leave()
    }

    val page = state.stage.page()
    LaunchedEffect(page) {
        if (page != ImportPage.REVIEW) preview.stop()
    }
    Box(modifier = Modifier.fillMaxSize()) {
        ImportBackdrop()
        Scaffold(
            contentWindowInsets = NavigationHostPageContentWindowInsets,
            containerColor = Color.Transparent,
            snackbarHost = {
                NeriSnackbarHost(hostState = snackbarHostState, bottomPadding = LocalMiniPlayerHeight.current)
            },
            topBar = { ImportTopBar(onBack = leave) }
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                ImportPages(
                    state = state,
                    session = session,
                    preview = preview,
                    snackbarHostState = snackbarHostState,
                    onOpenCandidates = { candidateRowIndex = it },
                    onOpenPlaylist = onOpenPlaylist,
                    onFinish = onBack,
                    modifier = Modifier.widthIn(max = 840.dp).fillMaxSize()
                )
            }
        }
    }

    candidateRowIndex?.let { index ->
        val row = state.rows.getOrNull(index)
        if (row == null) {
            candidateRowIndex = null
        } else {
            val previewState by preview.state.collectAsStateWithLifecycle()
            // 弹窗里的候选大多不在列表上，关掉后就没有地方停止了
            DisposableEffect(Unit) { onDispose { preview.stop() } }
            PlaylistImportCandidateSheet(
                row = row,
                preview = previewState,
                onPreview = preview::toggle,
                onSelect = { key ->
                    session.selectCandidate(index, key)
                    candidateRowIndex = null
                },
                onDismiss = { candidateRowIndex = null }
            )
        }
    }
    if (confirmLeave) {
        ImportLeaveDialog(
            onStay = { confirmLeave = false },
            onLeave = {
                confirmLeave = false
                session.backToInput()
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportTopBar(onBack: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(AppR.string.playlist_import_title)) },
        navigationIcon = {
            HapticIconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(CoreCommonR.string.cd_back)
                )
            }
        },
        windowInsets = WindowInsets.statusBars,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        )
    )
}

@Composable
private fun ImportPages(
    state: PlaylistImportUiState,
    session: PlaylistImportSession,
    preview: PlaylistImportPreview,
    snackbarHostState: SnackbarHostState,
    onOpenCandidates: (Int) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberStorageSafeScope()
    MiniPlayerRevealOnPageChange { state.stage.page() }
    AnimatedContent(
        targetState = state.stage.page(),
        modifier = modifier,
        transitionSpec = {
            fadeIn(tween(220, delayMillis = 60, easing = FastOutSlowInEasing)).togetherWith(fadeOut(tween(140)))
        },
        label = "playlist-import-page"
    ) { page ->
        when (page) {
            ImportPage.INPUT -> PlaylistImportInputContent(
                state = state,
                onTextChange = session::setText,
                onPaste = {
                    // 只在用户点了粘贴时才读剪贴板，系统会弹读取提示
                    scope.launch {
                        val pasted = clipboard.getClipEntry()?.clipData
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (pasted.isBlank()) {
                            snackbarHostState.showNeriSnackbar(
                                resources.getString(AppR.string.playlist_import_clipboard_empty)
                            )
                        } else {
                            session.setText(pasted)
                        }
                    }
                },
                onOrderChange = session::setOrder,
                onFirstLineIsSongChange = session::setFirstLineIsSong,
                onStart = {
                    keyboard?.hide()
                    session.startMatching()
                }
            )
            ImportPage.RESOLVING -> PlaylistImportProgressContent(
                title = stringResource(AppR.string.playlist_import_resolving),
                progress = state.progress,
                onCancel = session::backToInput
            )
            ImportPage.REVIEW -> PlaylistImportReviewContent(
                state = state,
                session = session,
                preview = preview,
                onOpenCandidates = onOpenCandidates
            )
            ImportPage.FINISH -> PlaylistImportFinishContent(
                state = state,
                onCancel = session::cancelImport,
                onOpenPlaylist = onOpenPlaylist,
                onImportAnother = session::reset,
                onFinish = onFinish
            )
        }
    }
}

@Composable
private fun ImportLeaveDialog(onStay: () -> Unit, onLeave: () -> Unit) {
    MiuixSettingsDialog(
        onDismissRequest = onStay,
        title = { Text(stringResource(AppR.string.playlist_import_leave_title)) },
        text = { DialogMessage(stringResource(AppR.string.playlist_import_leave_message)) },
        confirmButton = {
            MiuixSettingsButton(onClick = onLeave) { Text(stringResource(AppR.string.playlist_import_leave_confirm)) }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onStay) { Text(stringResource(AppR.string.playlist_import_leave_stay)) }
        }
    )
}

private fun PlaylistImportNotice.messageRes(): Int = when (this) {
    PlaylistImportNotice.NOTHING_FOUND -> AppR.string.playlist_import_error_nothing_found
    PlaylistImportNotice.LINKS_FAILED -> AppR.string.playlist_import_error_links_failed
    PlaylistImportNotice.NOTHING_SELECTED -> AppR.string.playlist_import_error_nothing_selected
    PlaylistImportNotice.NAME_RESERVED -> AppR.string.playlist_import_error_name_reserved
    PlaylistImportNotice.SAVE_FAILED -> AppR.string.playlist_import_error_save_failed
    PlaylistImportNotice.PREVIEW_FAILED -> AppR.string.playlist_import_error_preview_failed
    PlaylistImportNotice.PREVIEW_BLOCKED -> AppR.string.playlist_import_error_preview_blocked
}
