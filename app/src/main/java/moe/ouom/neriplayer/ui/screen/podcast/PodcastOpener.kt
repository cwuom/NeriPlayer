package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.runtime.staticCompositionLocalOf
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.ui.util.savedNonBlankString
import moe.ouom.neriplayer.ui.util.savedNumber
import moe.ouom.neriplayer.ui.util.savedString
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastCategorySource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListSource

/** 播客页面往外走的几个入口。首页和媒体库的外层各自提供，返回时回到原来的位置 */
internal class PodcastOpener(
    val open: (NeteasePodcastRadio) -> Unit,
    /** 播放搜到的单集 */
    val play: (List<SongItem>, Int) -> Unit = { _, _ -> },
    /** 首页一排播客的完整列表，或者一个分区 */
    val openList: (PodcastListSource) -> Unit = {}
) {
    /** 离开之前先做 [before] */
    fun after(before: () -> Unit) = PodcastOpener({ before(); open(it) }, play, { before(); openList(it) })
}

internal val LocalPodcastOpener = staticCompositionLocalOf<PodcastOpener?> { null }

/** 打开一档播客时记进「继续播放」，和歌单一样按最近打开排序 */
internal fun recordPodcastOpen(radio: NeteasePodcastRadio) {
    AppContainer.launchBackgroundIo {
        AppContainer.playlistUsageRepo.recordOpen(
            id = radio.id,
            name = radio.name,
            picUrl = radio.coverUrl,
            // 有的列表不给期数，记 0 会被当成空歌单删掉
            trackCount = radio.programCount.coerceAtLeast(1),
            source = PlaylistUsageRepository.SOURCE_NETEASE_PODCAST
        )
    }
}

/** 详情取到以后更新「继续播放」里的名字、封面和期数，列表里给的可能不全 */
internal fun refreshOpenedPodcast(radio: NeteasePodcastRadio) {
    if (radio.programCount <= 0) return
    AppContainer.launchBackgroundIo {
        AppContainer.playlistUsageRepo.updateInfo(
            id = radio.id,
            name = radio.name,
            picUrl = radio.coverUrl,
            trackCount = radio.programCount,
            source = PlaylistUsageRepository.SOURCE_NETEASE_PODCAST
        )
    }
}

/** 导航状态只存打开时已经知道的那些，其余的打开以后重新取 */
internal fun NeteasePodcastRadio.toSaveMap(): HashMap<String, Any?> = hashMapOf(
    "id" to id, "name" to name, "coverUrl" to coverUrl, "creatorName" to creatorName, "programCount" to programCount
)

internal fun restorePodcastRadio(saved: Map<*, *>?): NeteasePodcastRadio? {
    val id = saved?.savedNumber("id")?.toLong()?.takeIf { it > 0L } ?: return null
    return NeteasePodcastRadio(
        id = id,
        name = saved.savedNonBlankString("name") ?: return null,
        coverUrl = saved.savedString("coverUrl"),
        creatorName = saved.savedString("creatorName").orEmpty(),
        programCount = saved.savedNumber("programCount")?.toInt() ?: 0
    )
}

/** 分区没有固定的标识可查，把名字也存下来，恢复时不用先联网 */
internal fun PodcastListSource.toSaveMap(): HashMap<String, Any?> = when (this) {
    is HomePodcastSource -> hashMapOf("source" to name)
    is PodcastCategorySource -> hashMapOf("categoryId" to category.id, "categoryName" to category.name)
}

internal fun restorePodcastListSource(saved: Map<*, *>): PodcastListSource? {
    HomePodcastSource.entries.firstOrNull { it.name == saved["source"] }?.let { return it }
    val id = saved.savedNumber("categoryId")?.toLong()?.takeIf { it > 0L } ?: return null
    return saved.savedNonBlankString("categoryName")?.let { PodcastCategorySource(NeteasePodcastCategory(id, it)) }
}
