package moe.ouom.neriplayer.ui.screen.playlist.curation

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.curation.FolderArtworkLocator
import moe.ouom.neriplayer.data.local.media.curation.LocalMediaWriteAccess
import moe.ouom.neriplayer.data.local.media.curation.LocalMediaWriteAccessPlan
import moe.ouom.neriplayer.data.local.media.curation.StorageDocumentPath
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 单曲授权必须能核对原请求的目标目录，界面重建后无法核对的结果交由用户重试 */
internal class WriteAccessProgress(private val singleSong: Boolean) {
    val pendingConsents = ArrayDeque<PendingIntent>()
    var consentPendingItems = Int.MAX_VALUE
    private var folderPendingSongs = Int.MAX_VALUE
    private var expectedFolder: StorageDocumentPath? = null

    fun restart() {
        pendingConsents.clear()
        consentPendingItems = Int.MAX_VALUE
        folderPendingSongs = Int.MAX_VALUE
        expectedFolder = null
    }

    fun beginFolderRequest(plan: LocalMediaWriteAccessPlan.FolderGrant): Boolean {
        if (singleSong && plan.suggestedFolder == null) return false
        if (!writeAccessMadeProgress(folderPendingSongs, plan.pendingSongs)) return false
        folderPendingSongs = plan.pendingSongs
        expectedFolder = plan.suggestedFolder
        return true
    }

    fun consumeFolderResult(picked: Uri?): Uri? {
        val target = expectedFolder
        expectedFolder = null
        // 批量授权时建议目录只是公共上级，允许用户分次选择不同子目录或存储卷
        if (!singleSong) return picked
        if (target == null || picked == null || picked.scheme != ContentResolver.SCHEME_CONTENT ||
            picked.authority != FolderArtworkLocator.documentUriFor(target).authority ||
            picked.pathSegments.size != 2 || !DocumentsContract.isTreeUri(picked)
        ) return null
        val treeId = DocumentsContract.getTreeDocumentId(picked)
        return picked.takeIf { ':' in treeId && target.isInside(treeId) }
    }
}

/**
 * 每轮授权后待授权数量必须减少才继续弹出系统界面，否则（选错目录、系统没有记下授权）
 * 再弹只会让用户陷入循环
 */
internal fun writeAccessMadeProgress(previousPending: Int, pending: Int): Boolean = pending < previousPending

/**
 * 写入前集中申请媒体文件修改权限：都已可写时直接执行，否则依次完成系统授权
 * （Android 10 为授予歌曲所在文件夹）。每次系统界面返回都按 [songs] 重新规划，
 * 确认全部可写才执行 [onGranted]；拒绝或无法创建授权请求时回调 [onDenied]
 */
@Composable
internal fun rememberLocalCurationWriteAccessRequester(
    songs: () -> List<SongItem>,
    onGranted: () -> Unit,
    onDenied: () -> Unit
): () -> Unit = rememberMediaWriteAccessRequester(
    singleSong = false,
    resolvePlan = { context -> LocalMediaWriteAccess.plan(context, songs()) },
    onGranted = onGranted,
    onDenied = onDenied
)

private class SingleSongWriteRequest(val song: SongItem, val writeAudio: Boolean) {
    val result = CompletableDeferred<Boolean>()

    suspend fun plan(context: Context): LocalMediaWriteAccessPlan =
        if (writeAudio) LocalMediaWriteAccess.plan(context, listOf(song))
        else LocalMediaWriteAccess.planSidecars(context, song)
}

@Composable
internal fun rememberSingleSongWriteAccessRequester(): suspend (SongItem, Boolean) -> Boolean {
    // 系统返回前保持原请求，避免后来一次保存接收上一次的授权结果
    var pending by remember { mutableStateOf<SingleSongWriteRequest?>(null) }
    fun finish(granted: Boolean) {
        val request = pending ?: return
        pending = null
        request.result.complete(granted)
    }
    val launch = rememberMediaWriteAccessRequester(
        singleSong = true,
        resolvePlan = { context -> pending?.plan(context) ?: LocalMediaWriteAccessPlan.Ready },
        onGranted = { finish(true) },
        onDenied = { finish(false) }
    )
    DisposableEffect(Unit) {
        onDispose { pending?.result?.cancel() }
    }
    return { song, writeAudio ->
        if (pending != null) false else {
            val request = SingleSongWriteRequest(song, writeAudio)
            pending = request
            launch()
            request.result.await()
        }
    }
}

@Composable
private fun rememberMediaWriteAccessRequester(
    singleSong: Boolean,
    resolvePlan: suspend (Context) -> LocalMediaWriteAccessPlan,
    onGranted: () -> Unit,
    onDenied: () -> Unit
): () -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberStorageSafeScope()
    val currentPlan by rememberUpdatedState(resolvePlan)
    val granted by rememberUpdatedState(onGranted)
    val denied by rememberUpdatedState(onDenied)
    val progress = remember(singleSong) { WriteAccessProgress(singleSong) }
    var resolve: () -> Unit = {}
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            NPLogger.w("LocalCuration", "Media write consent denied: resultCode=${result.resultCode}")
            progress.pendingConsents.clear()
            denied()
        } else {
            progress.pendingConsents.removeFirstOrNull()
            resolve()
        }
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked ->
        val uri = progress.consumeFolderResult(picked)
        if (uri != null && takeLocalCurationFolderGrant(context, uri, requireWrite = true)) {
            LocalMediaSupport.invalidateSafReadCaches()
            resolve()
        } else denied()
    }
    resolve = resolve@{
        progress.pendingConsents.firstOrNull()?.let { next ->
            if (!consentLauncher.launchOrShowUnavailable(context, IntentSenderRequest.Builder(next.intentSender).build())) {
                denied()
            }
            return@resolve
        }
        scope.launch {
            val plan = runCatchingNonCancellation { currentPlan(context) }
                .getOrElse { LocalMediaWriteAccessPlan.Unavailable(it) }
            when (plan) {
                LocalMediaWriteAccessPlan.Ready -> granted()
                is LocalMediaWriteAccessPlan.SystemConsent -> {
                    // 用户同意后系统仍报告未授权时不再重复弹窗，交给写入结果逐首反馈
                    if (!writeAccessMadeProgress(progress.consentPendingItems, plan.pendingItems)) {
                        granted()
                        return@launch
                    }
                    progress.consentPendingItems = plan.pendingItems
                    progress.pendingConsents.addAll(plan.requests)
                    resolve()
                }
                is LocalMediaWriteAccessPlan.FolderGrant -> {
                    if (progress.beginFolderRequest(plan)) {
                        val folder = plan.suggestedFolder?.let(FolderArtworkLocator::documentUriFor)
                        if (!folderLauncher.launchOrShowUnavailable(context, folder)) denied()
                    } else {
                        denied()
                    }
                }
                is LocalMediaWriteAccessPlan.Unavailable -> {
                    NPLogger.w("LocalCuration", "Cannot plan local write access", plan.error)
                    denied()
                }
            }
        }
    }
    return remember(consentLauncher, folderLauncher) {
        {
            progress.restart()
            resolve()
        }
    }
}
