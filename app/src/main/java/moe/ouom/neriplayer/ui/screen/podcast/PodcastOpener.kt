package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.runtime.staticCompositionLocalOf
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.util.savedNonBlankString
import moe.ouom.neriplayer.ui.util.savedNumber
import moe.ouom.neriplayer.ui.util.savedString
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource

/** 播客页面往外走的几个入口。首页和媒体库的外层各自提供，返回时回到原来的位置 */
internal class PodcastOpener(
    val open: (NeteasePodcastRadio) -> Unit,
    /** 播放搜到的单集 */
    val play: (List<SongItem>, Int) -> Unit = { _, _ -> },
    /** 首页小模块的完整列表 */
    val openSection: (HomePodcastSource) -> Unit = {}
) {
    /** 离开之前先做 [before] */
    fun after(before: () -> Unit) = PodcastOpener({ before(); open(it) }, play, { before(); openSection(it) })
}

internal val LocalPodcastOpener = staticCompositionLocalOf<PodcastOpener?> { null }

/** 导航状态只存打开时已经知道的那些，其余的打开以后重新取 */
internal fun NeteasePodcastRadio.toSaveMap(): HashMap<String, Any?> = hashMapOf(
    "id" to id, "name" to name, "coverUrl" to coverUrl, "creatorName" to creatorName, "programCount" to programCount
)

internal fun restorePodcastRadio(saved: Map<String, Any?>?): NeteasePodcastRadio? {
    val id = saved?.savedNumber("id")?.toLong()?.takeIf { it > 0L } ?: return null
    return NeteasePodcastRadio(
        id = id,
        name = saved.savedNonBlankString("name") ?: return null,
        coverUrl = saved.savedString("coverUrl"),
        creatorName = saved.savedString("creatorName").orEmpty(),
        programCount = saved.savedNumber("programCount")?.toInt() ?: 0
    )
}
