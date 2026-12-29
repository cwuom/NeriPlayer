package moe.ouom.neriplayer.ui.screen.recognition

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.drop
import moe.ouom.neriplayer.ui.animation.LocalUnderFullPlayer
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.viewmodel.recognition.RecognitionInput
import moe.ouom.neriplayer.platform.recognition.session.RecognitionProblem
import moe.ouom.neriplayer.ui.viewmodel.recognition.SongRecognitionViewModel

/** 听歌识曲页：这里只管权限、授权和页面的来去，画面在 [SongRecognitionContent] */
@Composable
internal fun SongRecognitionScreen(onBack: () -> Unit) {
    val viewModel = songRecognitionViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val input by viewModel.input.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val start = rememberRecognitionStarter(viewModel)
    val activity = LocalActivity.current

    val covered = LocalUnderFullPlayer.current
    LifecycleStartEffect(viewModel) {
        // 回到应用时播放页还盖在上面，就还没看到结果
        if (covered?.value != true) viewModel.onShown()
        onStopOrDispose {
            // 旋转屏幕也会走到停止，这时不能打断正在听的
            if (activity?.isChangingConfigurations == true) return@onStopOrDispose
            // 应用切到后台时，界面先停、页面才跟着停；界面还在前面，就是去了应用里的别的页面
            val lifecycle = (activity as? LifecycleOwner)?.lifecycle
            viewModel.onHidden(appVisible = lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true)
        }
    }
    UnderFullPlayer(onCovered = { viewModel.onHidden(appVisible = true) }, onUncovered = viewModel::onShown)
    MiniPlayerRevealOnPageChange { state.songs.isEmpty() }
    SongRecognitionContent(
        state = state,
        input = input,
        soundprint = viewModel.soundprint,
        snackbar = snackbar,
        songActions = rememberRecognizedSongActions(snackbar),
        actions = remember(viewModel, start, onBack) {
            SongRecognitionActions(
                onBack = onBack,
                onStart = start,
                onStop = viewModel::stop,
                onChooseInput = viewModel::choose
            )
        }
    )
}

/** 归窗口所有，不归这一页：按了返回，正在等的答复也不会丢，再打开就能看到 */
@Composable
internal fun songRecognitionViewModel(): SongRecognitionViewModel =
    viewModel(viewModelStoreOwner = checkNotNull(LocalActivity.current as? ViewModelStoreOwner))

/** 展开的播放页盖在上面，这一页的生命周期不变；停止按钮已经看不见了，不能还在录音 */
@Composable
internal fun UnderFullPlayer(onCovered: () -> Unit, onUncovered: () -> Unit) {
    val covered = LocalUnderFullPlayer.current ?: return
    val cover by rememberUpdatedState(onCovered)
    val uncover by rememberUpdatedState(onUncovered)
    LaunchedEffect(covered) {
        snapshotFlow { covered.value }.drop(1).collect { if (it) cover() else uncover() }
    }
}

@Composable
private fun rememberRecognitionStarter(viewModel: SongRecognitionViewModel): () -> Unit {
    val context = LocalContext.current
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val granted = result.data?.takeIf { result.resultCode == Activity.RESULT_OK }
        if (granted != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) viewModel.listenToSystem(granted)
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.readFile(it.toString()) }
    }
    val listen: () -> Unit = {
        if (viewModel.input.value == RecognitionInput.SYSTEM_AUDIO) {
            consent.launchOrShowUnavailable(context, captureConsentIntent(context))
        } else {
            viewModel.listenToMicrophone()
        }
    }
    // 录系统声音同样要有录音权限
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else viewModel.report(RecognitionProblem.PERMISSION_DENIED)
    }
    return {
        when {
            viewModel.input.value == RecognitionInput.FILE ->
                file.launchOrShowUnavailable(context, arrayOf("audio/*", "video/*"))
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED -> listen()
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

private fun captureConsentIntent(context: Context): Intent {
    val manager = context.getSystemService(MediaProjectionManager::class.java)
    // 新系统默认让人挑一个应用来共享，而那样录到的声音只有它一家的；直接要整个屏幕，少一步也不会选错
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        return manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    }
    return manager.createScreenCaptureIntent()
}
