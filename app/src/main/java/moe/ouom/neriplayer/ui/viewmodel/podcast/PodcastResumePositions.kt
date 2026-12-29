package moe.ouom.neriplayer.ui.viewmodel.podcast

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.runtime.progress.resumablePositionMs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.platform.netease.mapping.toSongItem

/** 离开页面一会儿就不再跟着历史算，转个屏幕不用重来 */
internal val whileShown = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L)

/** 播放历史里每首歌听到哪，历史或设置一变就重新给一份。关掉“记忆播放进度”以后一首也没有 */
internal val rememberedPositions: Flow<(SongItem) -> Long> = flow {
    val history = AppContainer.playHistoryRepo
    emitAll(
        combine(history.historyFlow, AppContainer.settingsRepo.rememberLongFormPlaybackProgressFlow) { _, enabled ->
            if (enabled) history.rememberedPlaybackPositions() else { _ -> 0L }
        }
    )
}

/** 列表里没听完的几期上次听到哪，键是音频编号。没听过和已经听完的不在里面 */
internal fun Flow<PodcastListState<NeteasePodcastProgram>>.resumePositions(
    remembered: Flow<(SongItem) -> Long>,
    background: CoroutineDispatcher
): Flow<Map<Long, Long>> = combine(map { it.items }.distinctUntilChanged(), remembered) { items, positionOf ->
    items.associate { program ->
        val song = program.toSongItem()
        program.songId to song.resumablePositionMs(positionOf(song))
    }.filterValues { it > 0L }
}.flowOn(background)
