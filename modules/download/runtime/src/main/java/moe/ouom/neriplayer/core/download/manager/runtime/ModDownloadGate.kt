package moe.ouom.neriplayer.core.download.manager.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate

/** 一次问太多，模组来不及答完就会超时，被当作允许 */
private const val ASKED_AT_ONCE = 16

/** 用户要下载时先问模组。没有模组过问就直接开始；恢复和重试不走这里，不会再问 */
internal fun startAllowedByMods(
    scope: CoroutineScope, songs: List<SongItem>, gate: ModGate? = DownloadHosts.sources.modGate, start: (List<SongItem>) -> Unit
) {
    if (gate == null || !gate.asksBeforeDownload) return start(songs)
    scope.launch { allowedByMods(songs, gate).takeIf(List<SongItem>::isNotEmpty)?.let(start) }
}

private suspend fun allowedByMods(songs: List<SongItem>, gate: ModGate): List<SongItem> {
    val allowed = songs.chunked(ASKED_AT_ONCE).flatMap { some ->
        coroutineScope { some.map { song -> async { song.takeIf { gate.mayDownload(it) } } }.awaitAll() }
    }.filterNotNull()
    if (allowed.size < songs.size) NPLogger.i("NERI-Downloader", "模组拦下了 ${songs.size - allowed.size} 首歌的下载")
    return allowed
}
