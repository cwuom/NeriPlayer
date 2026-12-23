package moe.ouom.neriplayer.data.local.playlist

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation

suspend fun <T> runLocalPlaylistMutationSafely(
    operation: String,
    mutation: suspend () -> T
): Result<T> {
    return runCatchingNonCancellation(mutation).onFailure { error ->
        NPLogger.e("LocalPlaylistMutation", "$operation failed", error)
    }
}

/**
 * 用户确认过的歌单改动必须写完：发起它的面板或页面常常随即关闭，作用域一取消，
 * 写入就会无声丢掉，或者停在已落盘但界面没更新的状态。[onResult] 在页面关闭后仍会回调
 */
fun <T> CoroutineScope.launchLocalPlaylistMutation(
    operation: String,
    onResult: (Result<T>) -> Unit = {},
    mutation: suspend () -> T
): Job {
    return launch {
        onResult(withContext(NonCancellable) { runLocalPlaylistMutationSafely(operation, mutation) })
    }
}
