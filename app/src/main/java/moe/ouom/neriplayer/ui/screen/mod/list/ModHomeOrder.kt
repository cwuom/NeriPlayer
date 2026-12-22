package moe.ouom.neriplayer.ui.screen.mod.list

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.hook.ModCard
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary

/** 让模组整理首页的推荐。先照原样显示，模组答了再换上；没有模组要整理时原样返回 */
@Composable
internal fun rememberModHome(ui: HomeUiState): HomeUiState {
    val mods = LocalSongMenuMods.current ?: return ui
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val order = remember(mods, installed) {
        if (mods.lists.changesRecommendations) ModHomeOrder { it.ask(mods.lists) } else null
    } ?: return ui
    var answers by remember(order) { mutableIntStateOf(0) }
    LaunchedEffect(order, ui) { order.ask(ui) { answers++ } }
    return remember(order, ui, answers) { order.arrange(ui) }
}

/**
 * 记住每一组推荐被整理成了什么样。首页的状态变得很勤，内容没换的那几组不再重复问
 *
 * 只在主线程读写，问的时候才离开
 */
internal class ModHomeOrder(private val question: suspend (Group<*>) -> List<*>) {
    private val answers = IdentityHashMap<List<*>, List<*>>()

    suspend fun ask(ui: HomeUiState, onAnswer: () -> Unit) {
        for (group in groups(ui)) {
            if (group.items.isEmpty() || group.items in answers) continue
            answers[group.items] = withContext(Dispatchers.Default) { question(group) }
            onAnswer()
        }
        val shown = groups(ui).mapTo(ArrayList()) { it.items }
        answers.keys.retainAll { items -> shown.any { it === items } }
    }

    /** 模组把一组全拿掉时，连标题一起不显示 */
    fun arrange(ui: HomeUiState): HomeUiState = ui.copy(
        playlistSections = ui.playlistSections.map { it.copy(section = arranged(it.section)) },
        trendingSongSections = ui.trendingSongSections.map { it.copy(section = arranged(it.section)) },
        radarSongSections = ui.radarSongSections.map { it.copy(section = arranged(it.section)) },
        radarPlaylists = arranged(ui.radarPlaylists),
        ytMusicHomeShelves = ui.ytMusicHomeShelves.copy(
            items = ui.ytMusicHomeShelves.items.map { it.copy(items = answer(it.items)) }
                .filterIndexed { index, shelf -> shelf.items.isNotEmpty() || ui.ytMusicHomeShelves.items[index].items.isEmpty() }
        ),
        biliMusicRank = ui.biliMusicRank.copy(songs = answer(ui.biliMusicRank.songs)),
        biliMusicHot = arranged(ui.biliMusicHot)
    )

    private fun <T> arranged(section: HomeSectionState<T>): HomeSectionState<T> {
        val items = answer(section.items)
        return section.copy(items = items, hidden = section.hidden || items.isEmpty() && section.items.isNotEmpty())
    }

    @Suppress("UNCHECKED_CAST") // 放进去的就是同一个列表整理以后的样子
    private fun <T> answer(items: List<T>): List<T> = answers[items] as List<T>? ?: items

    /** 首页上的一组，[describe] 说明怎样把卡片写给模组看 */
    internal class Group<T : Any>(
        val source: String, val section: String, val items: List<T>, private val describe: ((T) -> ModCard)?
    ) {
        @Suppress("UNCHECKED_CAST") // 没有写怎样描述的都是歌曲
        suspend fun ask(lists: ModLists): List<*> =
            if (describe == null) lists.recommendedSongs(source, section, items as List<SongItem>)
            else lists.recommendedCards(source, section, items, describe)
    }

    private fun groups(ui: HomeUiState): Sequence<Group<*>> = sequence {
        for (it in ui.trendingSongSections + ui.radarSongSections) {
            yield(Group(ModSongs.SOURCE_NETEASE, it.source.name.lowercase(), it.section.items, null))
        }
        for (it in ui.playlistSections) {
            yield(Group(ModSongs.SOURCE_NETEASE, it.source.name.lowercase(), it.section.items, ::card))
        }
        yield(Group(ModSongs.SOURCE_NETEASE, "radar_playlists", ui.radarPlaylists.items, ::card))
        for (shelf in ui.ytMusicHomeShelves.items) {
            yield(Group(ModSongs.SOURCE_YOUTUBE, shelf.title, shelf.items) { ModCard(it.browseId.ifEmpty { it.videoId }, it.title, it.subtitle) })
        }
        yield(Group(ModSongs.SOURCE_BILIBILI, "music_rank", ui.biliMusicRank.songs) { ModCard(it.musicId, it.title, it.singer) })
        yield(Group(ModSongs.SOURCE_BILIBILI, "music_hot", ui.biliMusicHot.items) { ModCard(it.bvid, it.title, it.uploader) })
    }

    private fun card(playlist: PlaylistSummary) = ModCard(playlist.id.toString(), playlist.name)
}
