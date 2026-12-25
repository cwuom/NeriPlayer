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
    val candidateUrls: List<String> = emptyList(),
    /** 来源给这个文件的编号。地址换了、编号没变就还是同一个文件，下到一半的可以接着下 */
    val contentId: String? = null,
    /** 地址是 B 站的，请求要带 B 站的头；歌本身可以是别的平台的 */
    val fromBili: Boolean = false
)
