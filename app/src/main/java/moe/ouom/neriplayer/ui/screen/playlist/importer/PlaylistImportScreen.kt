package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportNotice
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSession
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportStage
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportViewModel

/** 匹配中和核对结果是同一页，切换时不该有转场 */
private enum class ImportPage { INPUT, RESOLVING, REVIEW, IMPORTING, DONE }

private fun PlaylistImportStage.page(): ImportPage = when (this) {
    PlaylistImportStage.INPUT -> ImportPage.INPUT
    PlaylistImportStage.RESOLVING -> ImportPage.RESOLVING
    PlaylistImportStage.MATCHING, PlaylistImportStage.REVIEW -> ImportPage.REVIEW
    PlaylistImportStage.IMPORTING -> ImportPage.IMPORTING
    PlaylistImportStage.DONE -> ImportPage.DONE
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistImportScreen(
    onBack: () -> Unit,
    onOpenPlaylist: (playlistId: Long) -> Unit
) {
    val viewModel: PlaylistImportViewModel = viewModel()
    val session = viewModel.session
    val state by session.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var confirmLeave by remember { mutableStateOf(false) }
    var candidateRowIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(session) {
        session.notices.collect { notice -> snackbarHostState.showNeriSnackbar(context.getString(notice.messageRes())) }
    }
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

    Box(modifier = Modifier.fillMaxSize()) {
    ImportAurora()
    Scaffold(
        contentWindowInsets = NavigationHostPageContentWindowInsets,
        containerColor = Color.Transparent,
        snackbarHost = {
            NeriSnackbarHost(hostState = snackbarHostState, bottomPadding = LocalMiniPlayerHeight.current)
        },
        topBar = {
            TopAppBar(
                title = {
                    // 输入页正文里已有同名的大标题，标题栏不再重复
                    if (state.stage != PlaylistImportStage.INPUT) {
                        Text(stringResource(AppR.string.playlist_import_title))
                    }
                },
                navigationIcon = {
                    HapticIconButton(onClick = leave) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(CoreCommonR.string.cd_back)
                        )
                    }
                },
                windowInsets = WindowInsets.statusBars,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        ImportPages(
            state = state,
            session = session,
            snackbarHostState = snackbarHostState,
            onOpenCandidates = { candidateRowIndex = it },
            onOpenPlaylist = onOpenPlaylist,
            onFinish = onBack,
            modifier = Modifier.fillMaxSize().padding(padding)
        )
    }
    }

    candidateRowIndex?.let { index ->
        val row = state.rows.getOrNull(index)
        if (row == null) {
            candidateRowIndex = null
        } else {
            PlaylistImportCandidateSheet(
                row = row,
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

@Composable
private fun ImportPages(
    state: PlaylistImportUiState,
    session: PlaylistImportSession,
    snackbarHostState: SnackbarHostState,
    onOpenCandidates: (Int) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    AnimatedContent(
        targetState = state.stage.page(),
        modifier = modifier,
        transitionSpec = {
            (fadeIn(tween(240, delayMillis = 60, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(320, easing = FastOutSlowInEasing)) { it / 12 })
                .togetherWith(fadeOut(tween(140)))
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
                                context.getString(AppR.string.playlist_import_clipboard_empty)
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
                onOpenCandidates = onOpenCandidates
            )
            ImportPage.IMPORTING -> PlaylistImportProgressContent(
                title = stringResource(
                    if (state.fetchLyrics) AppR.string.playlist_import_importing else AppR.string.playlist_import_importing_plain
                ),
                progress = state.progress,
                onCancel = session::cancelImport.takeUnless { state.committing }
            )
            ImportPage.DONE -> state.result?.let { result ->
                PlaylistImportDoneContent(
                    result = result,
                    coverUrls = remember(state.rows) {
                        state.rows.filter { it.willImport }.take(3).map { it.coverUrl }
                    },
                    onOpenPlaylist = { onOpenPlaylist(result.playlistId) },
                    onImportAnother = session::reset,
                    onFinish = onFinish
                )
            }
        }
    }
}

@Composable
private fun ImportLeaveDialog(onStay: () -> Unit, onLeave: () -> Unit) {
    MiuixSettingsDialog(
        onDismissRequest = onStay,
        title = { Text(stringResource(AppR.string.playlist_import_leave_title)) },
        text = { Text(stringResource(AppR.string.playlist_import_leave_message)) },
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
}
