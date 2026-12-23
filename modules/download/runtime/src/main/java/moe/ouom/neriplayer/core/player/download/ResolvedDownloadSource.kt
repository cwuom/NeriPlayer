package moe.ouom.neriplayer.core.player.download

import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType

internal data class ResolvedDownloadSource(
    val url: String,
    val mimeType: String? = null,
    val fileExtensionHint: String? = null,
    val streamType: YouTubePlayableStreamType = YouTubePlayableStreamType.DIRECT,
    val contentLength: Long? = null,
    val durationMs: Long? = null,
    val contentMd5: String? = null,
    /** 同一首歌的备用地址，前一个取不到时依次再试 */
    val candidateUrls: List<String> = emptyList()
)
