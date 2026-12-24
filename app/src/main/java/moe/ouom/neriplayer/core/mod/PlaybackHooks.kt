package moe.ouom.neriplayer.core.mod

import androidx.media3.common.Player
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.lyrics.output.PlayingLyricLine
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.ClimaxSpan
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.hook.MoodPart
import moe.ouom.neriplayer.mod.hook.SongAnalysis
import moe.ouom.neriplayer.mod.hook.SungLine
import moe.ouom.neriplayer.mod.hook.SungWord
import moe.ouom.neriplayer.mod.hook.reportAnalysis
import moe.ouom.neriplayer.mod.hook.reportCompleted
import moe.ouom.neriplayer.mod.hook.reportFavorite
import moe.ouom.neriplayer.mod.hook.reportLibrary
import moe.ouom.neriplayer.mod.hook.reportLine
import moe.ouom.neriplayer.mod.hook.reportQueue
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource
import moe.ouom.neriplayer.ui.component.insight.observeTrackInsight

/** 连着切歌时不必每一首都去问 */
private const val SETTLE_MILLIS = 1_000L
private const val QUEUE_QUIET_MILLIS = 300L
private const val LIBRARY_QUIET_MILLIS = 1_000L

/** 一下子变了很多首的是同步或导入，不逐首报 */
private const val MAX_FAVORITE_CHANGES = 20

/** 某一刻的全部本地歌单，[favorites] 是收藏里的歌 */
internal class PlaylistSnapshot(val playlists: List<LocalPlaylist>, val favorites: List<SongItem>)

/** 放一个队列时，换歌和播放命令紧挨着来，等这么一下就只问一次 */
private const val TOGETHER_MILLIS = 50L

private const val START_QUEUE = "PLAY_PLAYLIST"

/** 跟着播放器走的钩子和事件。每一样都只在真的有模组订阅时才运行，没有人要时只剩一个比较 */
internal suspend fun followPlaybackHooks(
    manager: ModManager, playback: ModPlayback, playlists: () -> Flow<PlaylistSnapshot>
): Unit = coroutineScope {
    val arranging = Mutex()
    launch { manager.whileWanted(ModHook.TrackCompleted) { PlayerScriptPort.completedSongs.collect(manager::reportCompleted) } }
    launch { manager.whileWanted(ModHook.QueueChanged) { reportQueueChanges(manager) } }
    launch { manager.whileWanted(ModHook.LibraryChanged) { reportLibraryChanges(manager, playlists()) } }
    launch { manager.whileWanted(ModHook.FavoriteChanged) { reportFavoriteChanges(playlists(), manager::reportFavorite) } }
    launch { manager.whileWanted(ModHook.LyricLine, ModHook.LyricWord) { reportLyrics(manager) } }
    launch { manager.whileWanted(ModHook.AudioAnalysis) { reportAnalysis(manager) } }
    launch { manager.whileWanted(ModHook.BeforeNext) { chooseNextSongs(playback, arranging) } }
    launch { manager.whileWanted(ModHook.ArrangeQueue) { arrangeQueues(playback, arranging) } }
    launch { correctSongs(manager, playback) }
}

internal suspend fun ModManager.whileWanted(vararg wanted: ModHook, follow: suspend () -> Unit) {
    mods.map { wanted.any(hooks::isActive) }.distinctUntilChanged().collectLatest { if (it) follow() }
}

/** 同 [whileWanted]，订阅的模组换了一批或者更新了也从头来过，被关掉的那个留下的东西由 [follow] 收走 */
internal suspend fun ModManager.whileAnswered(hook: ModHook, follow: suspend () -> Unit) =
    listenersOf(hook).distinctUntilChanged().collectLatest { if (it.isNotEmpty()) follow() }

/** 订阅了 [hook] 的模组，各自是哪个版本 */
internal fun ModManager.listenersOf(hook: ModHook): Flow<List<Any>> =
    mods.map { all -> hooks.listeners(hook).map { id -> id to all.firstOrNull { it.id == id }?.sha256 } }

/** 正在播放的歌。打开应用时恢复的上一首要等真的开始播放才算，不为它启动模组 */
private fun startedSongs() = PlayerManager.currentSongFlow.filterNotNull().distinctUntilChangedBy(SongItem::stableKey)

internal suspend fun awaitPlaying() = PlayerManager.isPlayingFlow.first { it }

@OptIn(FlowPreview::class)
private suspend fun reportQueueChanges(manager: ModManager) =
    PlayerManager.currentQueueFlow.drop(1).debounce(QUEUE_QUIET_MILLIS).collect { manager.reportQueue(it.size, PlayerScriptPort.queueIndex) }

@OptIn(FlowPreview::class)
private suspend fun reportLibraryChanges(manager: ModManager, playlists: Flow<*>) =
    playlists.drop(1).debounce(LIBRARY_QUIET_MILLIS).collect { manager.reportLibrary() }

/** 歌单从磁盘读出来之前是空的，读出来的那一次不算收藏 */
@OptIn(FlowPreview::class)
internal suspend fun reportFavoriteChanges(playlists: Flow<PlaylistSnapshot>, report: suspend (SongItem, Boolean) -> Unit) {
    val favorites = playlists.filter { it.playlists.isNotEmpty() }.map { it.favorites }.distinctUntilChanged()
    // 从读出来的那一刻比起，之后马上收藏的也算
    var before = favorites.first()
    favorites.debounce(LIBRARY_QUIET_MILLIS).collect { now ->
        val changes = favoriteChanges(before, now)
        before = now
        if (changes.size <= MAX_FAVORITE_CHANGES) changes.forEach { (song, favorite) -> report(song, favorite) }
    }
}

/** 哪些歌新收藏了，哪些取消了。只换了顺序或改了歌名的不算 */
internal fun favoriteChanges(before: List<SongItem>, now: List<SongItem>): List<Pair<SongItem, Boolean>> {
    val old = before.associateBy(SongItem::stableKey)
    val new = now.associateBy(SongItem::stableKey)
    return (new - old.keys).values.map { it to true } + (old - new.keys).values.map { it to false }
}

private suspend fun reportLyrics(manager: ModManager) {
    var last: PlayingLyricLine? = null
    PlayerScriptPort.provideLyricLines(true)
    try {
        combine(
            PlayerScriptPort.lyricLine, PlayerManager.isPlayingFlow, PlayerManager.playbackSoundStateFlow.map { it.speed }.distinctUntilChanged(), ::Triple
        ).collect { (line, playing, speed) ->
            val song = PlayerManager.currentSongFlow.value ?: return@collect
            // 换行时行里带着准确的位置，暂停和变速时没有新的行，用播放器此刻的位置
            val position = if (line != null && line !== last) line.positionMs else PlayerManager.playbackPositionFlow.value
            last = line
            manager.reportLine(song, sungLine(line, song.stableKey()), playing, position, speed, System.currentTimeMillis())
        }
    } finally {
        PlayerScriptPort.provideLyricLines(false)
    }
}

/** 歌词还没加载、属于上一首歌，或者两句之间，都当作没有在唱 */
internal fun sungLine(line: PlayingLyricLine?, songKey: String): SungLine {
    val entry = line?.entry?.takeIf { line.songKey == songKey } ?: return SungLine(-1, "", null, 0L, 0L, emptyList())
    fun inSong(lyricMs: Long) = max(0L, lyricMs - line.offsetMs)
    var from = 0
    val words = entry.words.orEmpty().mapNotNull { word ->
        val to = (from + word.charCount).coerceAtMost(entry.text.length)
        val text = entry.text.substring(from, to)
        from = to
        if (text.isEmpty()) null else SungWord(text, inSong(word.startTimeMs), inSong(word.endTimeMs))
    }
    return SungLine(line.index, entry.text, line.translation, inSong(entry.startTimeMs), inSong(entry.endTimeMs), words)
}

/** 结论可能晚于开始播放才算出来，也可能先有高潮再有情绪，有变化就再送一次 */
private suspend fun reportAnalysis(manager: ModManager) = startedSongs().collectLatest { song ->
    awaitPlaying()
    observeTrackInsight(
        song.stableKey(), NeteaseTrackInsightSource.subjectOf(song)?.toString(), PlayerManager.playbackDurationFlow.value.takeIf { it > 0L },
        AppContainer.trackInsightRepo, AppContainer.settingsRepo
    ).map { it.insight }.filterNotNull().distinctUntilChanged().collect { insight ->
        analysisOf(insight)?.let { manager.reportAnalysis(song, it) }
    }
}

internal fun analysisOf(insight: TrackInsight): SongAnalysis? {
    val mood = insight.mood
    // 粗略估计的主高潮还没有得到印证，应用自己也不画出来
    val chorus = insight.chorus?.takeIf { !it.tentative }
    if (mood == null && chorus == null) return null
    return SongAnalysis(
        bpm = mood?.bpm,
        climaxes = chorus?.let { listOf(it.main) + it.others }.orEmpty().sortedBy(ChorusSpan::startMs).map { ClimaxSpan(it.startMs, it.endMs) },
        moods = mood?.moods.orEmpty().map { MoodPart(it.mood.storageKey, it.weight, energy = it.mood.arousal, brightness = it.mood.valence) },
        tags = mood?.tags.orEmpty()
    )
}

/** 换歌，或者重新放了一个队列。放的还是同一首时，后面排的已经换了，也要重新问 */
internal fun queueStarts(songs: Flow<SongItem>, commands: Flow<PlaybackCommand>): Flow<SongItem> =
    merge(songs, commands.filter { it.type == START_QUEUE }.mapNotNull { it.queue?.getOrNull(it.currentIndex ?: -1) })

/** 提前问，等到这首放完才问会让两首歌之间断开 */
private suspend fun chooseNextSongs(playback: ModPlayback, arranging: Mutex) = queueStarts(
    startedSongs(), PlayerManager.playbackCommandFlow
).collectLatest { song ->
    awaitPlaying()
    delay(SETTLE_MILLIS)
    // 队列还在排的时候先等着。这时插一首进去，队列和拿去问的就不一样了，排好的只能丢掉
    arranging.withLock {}
    if (PlayerScriptPort.queueIsShared || PlayerManager.repeatModeFlow.value == Player.REPEAT_MODE_ONE) return@collectLatest
    // 随机播放时下一首还没有定下来
    val next = if (PlayerManager.shuffleModeFlow.value) null else PlayerManager.currentQueueFlow.value.getOrNull(PlayerScriptPort.queueIndex + 1)
    val chosen = playback.next(song, next) ?: return@collectLatest
    if (chosen.sameIdentityAs(song) || next != null && chosen.sameIdentityAs(next)) return@collectLatest
    withContext(Dispatchers.Main) { PlayerScriptPort.insertNext(after = song, chosen) }
}

/** 点的那首歌马上就放，队列随后换成排好的。模组自己放的队列不再拿去问，不然会没完没了 */
private suspend fun arrangeQueues(playback: ModPlayback, arranging: Mutex) = PlayerManager.playbackCommandFlow.onStart {
    // 没有人排队列的时候，记号没有人来认
    PlayerModPlayer.started.forget()
}.filter { it.type == START_QUEUE && it.source == PlaybackCommandSource.LOCAL }.collectLatest { command ->
    val songs = command.queue.orEmpty()
    val index = command.currentIndex ?: return@collectLatest
    if (PlayerModPlayer.started.take(songs) || index !in songs.indices || PlayerScriptPort.queueIsShared) return@collectLatest
    arranging.withLock {
        val arranged = playback.arrange(songs, index)
        if (arranged !== songs) withContext(Dispatchers.Main) { PlayerScriptPort.rearrangeQueue(songs, arranged) }
    }
}

/** 回答的模组装了新版本、改了设置或者停用了，都先改回原来的样子，再拿原来的歌名重新问 */
private suspend fun correctSongs(manager: ModManager, playback: ModPlayback) =
    manager.mods.map { manager.answering(ModHook.LoadMetadata, ModHook.LoadCover) }.distinctUntilChanged().collectLatest { mods ->
        if (mods.isEmpty()) return@collectLatest
        val corrections = SongCorrections(playback::details) { song, wanted ->
            withContext(Dispatchers.Main) { PlayerScriptPort.relabel(song, wanted) }
        }
        try {
            corrections.follow(queueStarts(startedSongs(), PlayerManager.playbackCommandFlow), ::awaitPlaying) {
                PlayerManager.currentQueueFlow.value.getOrNull(PlayerScriptPort.queueIndex + 1)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { PlayerScriptPort.restoreLabels(corrections::before) }
        }
    }

/** 每次开始播放时改好这一首。重新放一个队列时，队列里又是歌单里原来的样子，放的还是同一首也要再改一次 */
internal suspend fun SongCorrections.follow(starts: Flow<SongItem>, playing: suspend () -> Unit, next: () -> SongItem?) =
    starts.collectLatest { song ->
        playing()
        delay(TOGETHER_MILLIS)
        correct(song)
        // 下一首提前问好，切过去时一开始就是对的
        delay(SETTLE_MILLIS)
        next()?.let { correct(it) }
    }
