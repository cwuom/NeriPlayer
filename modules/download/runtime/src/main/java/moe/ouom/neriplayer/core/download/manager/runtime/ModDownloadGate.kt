package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.SongLabels

/** 一次问太多，模组来不及答完就会超时，被当作允许 */
private const val ASKED_AT_ONCE = 16

/**
 * 用户要下载时先问模组。没有模组过问就直接开始；恢复和重试不走这里，不会再问
 *
 * [ticket] 在取消全部下载时会变。等模组回答的工夫取消了，答完也不再开始
 */
internal fun startAllowedByMods(
    scope: CoroutineScope, songs: List<SongItem>, ticket: () -> Long, gate: ModGate? = DownloadHosts.sources.modGate,
    start: (List<SongItem>) -> Unit
) {
    // 文件名和标签用歌曲原来的信息，模组改过的只拿来显示
    val wanted = songs.map(SongLabels::original)
    if (gate == null || !gate.asksBeforeDownload) return start(wanted)
    val asked = ticket()
    scope.launch { startAnswered(wanted, gate, asked, ticket, start) }
}

/** 和 [startAllowedByMods] 一样，只是等模组都答完，返回真的开始了几首。等的人中途走了，用户点过头的下载照样开始 */
internal suspend fun countAllowedByMods(
    scope: CoroutineScope, songs: List<SongItem>, ticket: () -> Long, gate: ModGate? = DownloadHosts.sources.modGate,
    start: (List<SongItem>) -> Unit
): Int {
    val wanted = songs.map(SongLabels::original)
    if (gate == null || !gate.asksBeforeDownload) return wanted.size.also { start(wanted) }
    val asked = ticket()
    // 换到下载自己的协程里问，叫它的模组被用户点过这件事不能带给别的模组
    return scope.async { startAnswered(wanted, gate, asked, ticket, start) }.await()
}

private suspend fun startAnswered(
    songs: List<SongItem>, gate: ModGate, asked: Long, ticket: () -> Long, start: (List<SongItem>) -> Unit
): Int {
    val allowed = ask(songs, gate)
    if (allowed.isEmpty() || ticket() != asked) return 0
    start(allowed)
    return allowed.size
}

/** 模组替用户下载时用，返回真的开始了几首 */
suspend fun startBatchDownloadCounted(context: Context, songs: List<SongItem>): Int {
    val downloads = GlobalDownloadManager
    return countAllowedByMods(downloads.scope, songs, downloads.downloadAdmissionGate::ticket) {
        downloads.startBatchDownload(context, it, skipTrafficRiskPrompt = false)
    }
}

/** 自动下载收藏时用。被拦下的就当作处理过了，不会隔一会儿再问 */
internal suspend fun allowedByMods(songs: List<SongItem>, gate: ModGate? = DownloadHosts.sources.modGate): List<SongItem> {
    val wanted = songs.map(SongLabels::original)
    return if (gate == null || !gate.asksBeforeDownload) wanted else ask(wanted, gate)
}

private suspend fun ask(songs: List<SongItem>, gate: ModGate): List<SongItem> {
    val allowed = songs.chunked(ASKED_AT_ONCE).flatMap { some ->
        coroutineScope { some.map { song -> async { song.takeIf { gate.mayDownload(it) } } }.awaitAll() }
    }.filterNotNull()
    if (allowed.size < songs.size) NPLogger.i("NERI-Downloader", "模组拦下了 ${songs.size - allowed.size} 首歌的下载")
    return allowed
}

/** 写进文件的歌名和歌手。没有模组要改时就是 [song] 自己，只看一次内存里的标记 */
internal suspend fun taggedByMods(song: SongItem, gate: ModGate? = DownloadHosts.sources.modGate): SongItem =
    if (gate == null || !gate.changesTags) song else gate.tagged(song)
