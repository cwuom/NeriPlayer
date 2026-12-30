package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.mod.LIBRARY_QUIET_MILLIS
import moe.ouom.neriplayer.core.mod.SETTLE_MILLIS
import moe.ouom.neriplayer.core.mod.SongCorrections
import moe.ouom.neriplayer.core.mod.analysisOf
import moe.ouom.neriplayer.core.mod.follow
import moe.ouom.neriplayer.core.mod.reportFavoriteChanges
import moe.ouom.neriplayer.core.mod.whileWanted
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.RepeatMode
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.hook.reportAnalysis
import moe.ouom.neriplayer.mod.hook.reportCompleted
import moe.ouom.neriplayer.mod.hook.reportFavorite
import moe.ouom.neriplayer.mod.hook.reportLibrary
import moe.ouom.neriplayer.mod.hook.reportQueue
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.source.ModPlays

/** 跟着播放器走的钩子和事件，规则和安卓一样。每一样都只在真的有模组订阅时才运行，没有人要时只剩一个比较 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
internal class HostHooks(
    private val manager: ModManager, private val playback: ModPlayback, private val player: PlayerController, private val host: HostPlayer,
    private val songs: SongBridge, private val library: LibraryStore, private val insights: SongInsights, private val lines: ModLyricLines,
    private val main: CoroutineDispatcher, private val plays: ModPlays, private val dislikes: PlaybackDislikes
) {
    /** 正在问队列怎么排 */
    private val arranging = Mutex()

    suspend fun follow(): Unit = coroutineScope {
        launch { manager.mods.map { Triple(playback.asksBeforePlay, playback.choosesQuality, playback.asksWhenLimited) }.distinctUntilChanged().drop(1).collect { withContext(main) { player.onGateChanged() } } }
        on(ModHook.TrackChanged) { reportTracks() }
        on(ModHook.StateChanged) { reportStates() }
        launch { followFinishedSongs() }
        on(ModHook.TrackCompleted) { player.finishedPlays.filter { it.ended }.collect { manager.reportCompleted(songs.item(it.song)) } }
        on(ModHook.QueueChanged) { reportQueueChanges() }
        on(ModHook.LibraryChanged) { reportLibraryChanges() }
        on(ModHook.FavoriteChanged) { reportFavoriteChanges(favorites(), manager::reportFavorite) }
        on(ModHook.LyricLine, ModHook.LyricWord) { lines.follow() }
        on(ModHook.AudioAnalysis) { reportAnalysis() }
        on(ModHook.BeforeNext) { chooseNextSongs() }
        on(ModHook.ArrangeQueue) { arrangeQueues() }
        launch { correctSongs() }
    }

    private fun CoroutineScope.on(vararg hooks: ModHook, follow: suspend () -> Unit) = launch { manager.whileWanted(*hooks, follow = follow) }

    // region 事件

    private suspend fun reportTracks() = player.state.distinctUntilChangedBy { it.song?.key }.drop(1).collect { state ->
        manager.report(ModHook.TrackChanged) { host.stateOf(state, positionMs = 0L) }
    }

    private suspend fun reportStates() = player.state.distinctUntilChangedBy { it.wantsToPlay }.drop(1).collect { state ->
        val position = withContext(main) { player.positionMs() }
        manager.report(ModHook.StateChanged) { host.stateOf(state, positionMs = position) }
    }

    /** 有模组订阅，或者有平台要记播放记录时才跟 */
    private suspend fun followFinishedSongs() =
        manager.mods.map { manager.hooks.isActive(ModHook.TrackFinished) || plays.wanted }.distinctUntilChanged().collectLatest { if (it) reportFinishedSongs() }

    private suspend fun reportFinishedSongs() = coroutineScope {
        player.finishedPlays.filter { it.completed || it.heardMs >= HEARD_MILLIS }.collect {
            val song = songs.item(it.song)
            manager.reportFinished(song, it.heardMs, it.completed)
            // 平台可能很久才回答，不能耽误下一首
            launch { plays.report(song, it.heardMs, it.completed) }
        }
    }

    private suspend fun reportQueueChanges() =
        player.state.map { it.queue }.distinctUntilChanged { old, new -> old.songs === new.songs }.drop(1).debounce(QUEUE_QUIET_MILLIS).collect {
            val queue = player.current.queue
            manager.reportQueue(queue.songs.size, queue.index)
        }

    /** 播放和下载也会让曲库的计数变，歌单本身变了才报 */
    private suspend fun reportLibraryChanges() {
        var before = library.playlistsDigest()
        library.revision.drop(1).debounce(LIBRARY_QUIET_MILLIS).collect {
            val now = library.playlistsDigest()
            if (now != before) manager.reportLibrary()
            before = now
        }
    }

    private fun favorites() = library.revision.map { library.favoriteKeys() }.distinctUntilChanged().map { songs.items(library.playlistSongs(FAVORITES_ID)) }

    /** 结论可能晚于开始播放才算出来，也可能先有高潮再有情绪，有变化就再送一次 */
    private suspend fun reportAnalysis() = startedSongs().collectLatest { song ->
        awaitPlaying()
        val durationMs = player.current.durationMs.takeIf { it > 0L } ?: song.durationMs
        insights.revision.map { insights.fused(song.key, durationMs) }.filterNotNull().distinctUntilChanged().collect { insight ->
            analysisOf(insight)?.let { manager.reportAnalysis(songs.item(song), it) }
        }
    }

    // endregion

    // region 放什么

    /** 正在播放的歌。打开应用时恢复的上一首要等真的开始播放才算，不为它启动模组 */
    private fun startedSongs(): Flow<Song> = player.state.map { it.song }.filterNotNull().distinctUntilChangedBy { it.key }

    private suspend fun awaitPlaying() = player.state.first { it.status == PlaybackStatus.PLAYING }

    /** 换歌，或者重新放了一个队列。放的还是同一首时，后面排的已经换了，也要重新问 */
    private fun startedQueues(): Flow<Song> = merge(startedSongs(), player.queueStarts.mapNotNull { it.songs.getOrNull(it.index) })

    /** 提前问，等到这首放完才问会让两首歌之间断开 */
    private suspend fun chooseNextSongs() =
        startedQueues().collectLatest { song ->
            awaitPlaying()
            delay(SETTLE_MILLIS)
            // 队列还在排的时候先等着。这时插一首进去，队列和拿去问的就不一样了，排好的只能丢掉
            arranging.withLock {}
            val queue = player.current.queue
            if (withContext(main) { player.isShared } || queue.repeat == RepeatMode.ONE || queue.current?.key != song.key) return@collectLatest
            // 随机播放时下一首还没有定下来
            val next = if (queue.shuffled) null else player.songAhead(queue)
            val chosen = playback.next(songs.item(song), next?.let(songs::item))?.let { songs.song(it) } ?: return@collectLatest
            // 名单里的排进去也会被跳过
            if (chosen.key == song.key || chosen.key == next?.key || dislikes.blocks(chosen)) return@collectLatest
            withContext(main) { if (!player.isShared && player.current.song?.key == song.key) player.playNext(listOf(chosen)) }
        }

    /** 点的那首歌马上就放，队列随后换成排好的。模组自己放的队列不再拿去问，不然会没完没了 */
    private suspend fun arrangeQueues() = player.queueStarts.filter { !it.isFromMod && it.index in it.songs.indices }.collectLatest { start ->
        if (withContext(main) { player.isShared }) return@collectLatest
        arranging.withLock {
            val items = songs.items(start.songs)
            val arranged = playback.arrange(items, start.index)
            if (arranged === items) return@withLock
            val wanted = songs.songs(arranged)
            withContext(main) { player.rearrange(start.songs, wanted) }
        }
    }

    // endregion

    // region 歌名和封面

    /** 回答的模组装了新版本、改了设置或者停用了，都先改回原来的样子，再拿原来的歌名重新问 */
    private suspend fun correctSongs() =
        manager.mods.map { manager.answering(ModHook.LoadMetadata, ModHook.LoadCover) }.distinctUntilChanged().collectLatest { mods ->
            if (mods.isEmpty()) return@collectLatest
            val corrections = SongCorrections(playback::details) { asked, wanted ->
                val key = songs.song(asked)?.key
                withContext(main) { player.relabel { if (it.key == key) songs.relabeled(it, wanted) else it } }
            }
            try {
                corrections.follow(startedQueues().map(songs::item), ::awaitPlaying) {
                    player.songAhead(player.current.queue)?.let(songs::item)
                }
            } finally {
                withContext(NonCancellable + main) { player.relabel { restored(it, corrections) } }
            }
        }

    private fun restored(song: Song, corrections: SongCorrections): Song {
        val item = songs.look(song)
        val before = corrections.before(item)
        return if (before === item) song else songs.relabeled(song, before)
    }

    // endregion

    private companion object {
        /** 一次加很多首歌时队列会连着变几次 */
        const val QUEUE_QUIET_MILLIS = 300L

        /** 被模组拦下的歌只响一瞬间，不算听过 */
        const val HEARD_MILLIS = 1_000L
    }
}
