package moe.ouom.neriplayer.core.player.download

import java.io.File
import moe.ouom.neriplayer.data.model.SongItem
import okhttp3.Request

internal data class PreparedDownloadAttempt(
    val resolved: ResolvedDownloadSource,
    val workingSong: SongItem,
    val request: Request,
    val transportKind: DownloadTransportKind,
    val fileName: String,
    val mimeType: String?,
    val workingFile: File
)
