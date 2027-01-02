package moe.ouom.neriplayer.core.download.quality

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSourceLevels
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

/** 一次下载的音质从哪里来 */
internal sealed interface DownloadQualityChoice {
    /** 用设置里存的。没有人在旁边回答的下载都用它 */
    data object FromSettings : DownloadQualityChoice

    /** 用户打开了「下载前询问音质」就先问，没打开时和 [FromSettings] 一样 */
    data object Ask : DownloadQualityChoice

    data class Chosen(val quality: DownloadAudioQualitySelection) : DownloadQualityChoice
}

internal val DownloadQualityChoice.chosen: DownloadAudioQualitySelection?
    get() = (this as? DownloadQualityChoice.Chosen)?.quality

/** 能单独选音质的内置平台。自建服务器给的就是原文件，没得选 */
enum class DownloadQualityPlatform { Netease, YouTube, Bilibili }

/** 等用户选音质的一次下载。还没有写进下载队列，不回答就什么都不留下 */
data class DownloadQualityRequest(
    val id: Long,
    val songs: List<SongItem>,
    val isBatch: Boolean,
    val platforms: List<DownloadQualityPlatform>,
    val mods: List<ModSourceLevels>,
    /** 弹出来时先选中的档位 */
    val suggested: DownloadAudioQualitySelection,
    /** 选好音质、批次真的建好以后调用 */
    val onStarted: () -> Unit = {}
)
