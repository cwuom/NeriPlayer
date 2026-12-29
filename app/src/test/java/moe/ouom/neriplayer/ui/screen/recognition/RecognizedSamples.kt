package moe.ouom.neriplayer.ui.screen.recognition

import kotlin.math.sin
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.recognition.RecognizedSong
import moe.ouom.neriplayer.platform.recognition.session.SOUNDPRINT_BARS
import moe.ouom.neriplayer.platform.recognition.session.Soundprint
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowActions

/** 歌曲封面会先问本机有没有下载过 */
internal fun bindSongCovers() = LocalMediaHostAccess.bind(
    downloads = AndroidLocalMediaDownloads,
    covers = AndroidLocalMediaCovers,
    crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
)

/** 录到一半的样子 */
internal fun halfASoundprint(): Soundprint {
    val levels = FloatArray(SOUNDPRINT_BARS / 2) { bar -> 0.55f + 0.2f * sin(bar * 0.9f) + 0.15f * sin(bar * 2.3f) }
    return Soundprint(levels, now = 0.8f)
}

/** 编出来的歌，三种把握各一首 */
internal fun recognizedSamples(): List<RecognizedSong> = listOf(
    RecognizedSong(sample(1, "没有寄出的信", "林夏", "清晨的第一班电车"), ImportMatchSource.NETEASE, 96, setOf("netease")),
    RecognizedSong(sample(2, "没有寄出的信 (Live)", "林夏", "海边的夏夜现场"), ImportMatchSource.NETEASE, 74, setOf("netease")),
    RecognizedSong(sample(3, "【钢琴】没有寄出的信", "一只弹琴的猫", ""), ImportMatchSource.BILIBILI, 58, setOf("netease"))
)

private fun sample(id: Long, name: String, artist: String, album: String) = SongItem(
    id = id, name = name, artist = artist, album = album, albumId = id, durationMs = 214_000L, coverUrl = null
)

internal fun recordingActions(record: (action: String, song: SongItem) -> Unit) = RecognizedSongActions(
    favoritesReady = true,
    isFavorite = { false },
    forSong = { song ->
        ExploreSongRowActions(
            onClick = { record("play", song) },
            onPlayNow = { record("now", song) },
            onPlayNext = { record("next", song) },
            onAddToQueueEnd = { record("last", song) },
            onDownload = { record("download", song) },
            onToggleFavorite = { record("favorite", song) },
            onCopyInfo = { record("copy", song) }
        )
    }
)
