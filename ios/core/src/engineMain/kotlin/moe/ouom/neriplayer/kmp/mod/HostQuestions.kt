package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.mod.signal.ENDING_SETTLE_MILLIS
import moe.ouom.neriplayer.core.mod.signal.newSongs
import moe.ouom.neriplayer.core.mod.whileAnswered
import moe.ouom.neriplayer.core.mod.whileWanted
import moe.ouom.neriplayer.core.player.mods.ModFailureGate
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.ModRecovery
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.FailedPlay
import moe.ouom.neriplayer.kmp.playback.FailureAnswer
import moe.ouom.neriplayer.kmp.playback.LimitAnswer
import moe.ouom.neriplayer.kmp.playback.PlaybackGate
import moe.ouom.neriplayer.kmp.playback.PlaybackOptions
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayQueue
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.RepeatMode
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.ModNetwork
import moe.ouom.neriplayer.mod.hook.ModOutput
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.manifest.ModHook

/** 放一首歌之前、放不了的时候问模组 */
internal class HostGate(
    private val playback: ModPlayback, private val songs: SongBridge, private val screen: HostScreen, private val facts: ModDeviceFacts,
    private val limitOf: (Song, ResolvedStream?) -> PlaybackLimit?
) : PlaybackGate {
    override val asks: Boolean get() = playback.asksBeforePlay
    override suspend fun mayPlay(song: Song): Boolean = playback.mayPlay(songs.item(song))
    override fun onAllRefused() = screen.say(ModNotice(ModNoticeKind.REFUSED_QUEUE))

    override val choosesQuality: Boolean get() = playback.choosesQuality

    /** 本地和自建服务器上的歌没有档位可选 */
    override suspend fun chosen(song: Song, options: PlaybackOptions): PlaybackOptions {
        if (song.platform == Platform.LOCAL || song.platform == Platform.SUBSONIC) return options
        val network = if (facts.network.value?.network == ModNetwork.Cellular) TrafficNetworkType.MOBILE else TrafficNetworkType.WIFI
        val level = playback.quality(songs.item(song), options.quality(song.platform).forMods, network) ?: return options
        val wanted = qualitiesForMods[level] ?: return options
        return options.with(song.platform, if (AudioQuality.options(song.platform).isEmpty()) wanted else wanted.fit(song.platform))
    }

    override val asksWhenLimited: Boolean get() = playback.asksWhenLimited

    override suspend fun limited(song: Song, stream: ResolvedStream?): LimitAnswer? {
        val limit = if (asksWhenLimited) limitOf(song, stream) else null
        return when (playback.limited(songs.item(song), limit ?: return null)) {
            ModLimitAnswer.Play -> LimitAnswer.PLAY
            ModLimitAnswer.Skip -> LimitAnswer.SKIP
            ModLimitAnswer.Stop -> LimitAnswer.STOP
            null -> null
        }
    }

    private val failures = ModFailureGate { playback }

    override fun onFailure(scope: CoroutineScope, failure: FailedPlay, failuresInRow: Int, decide: (FailureAnswer) -> Unit): Boolean =
        failures.ask(scope, songs.item(failure.song), failure.reason, failuresInRow) {
            decide(
                when (it) {
                    ModRecovery.Retry -> FailureAnswer.RETRY
                    ModRecovery.Skip -> FailureAnswer.SKIP
                    ModRecovery.Stop -> FailureAnswer.STOP
                }
            )
        }
}

/** 锁屏和控制中心上显示的两行字，null 表示这一行照旧 */
data class ModShownText(val songKey: String, val title: String?, val subtitle: String?)

/** 播放时要问模组的两件事：队列放完了接着放什么，锁屏上写什么。规则和安卓一样 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class HostQuestions(
    private val manager: ModManager, private val playback: ModPlayback, private val player: PlayerController, private val songs: SongBridge,
    private val lines: ModLyricLines, private val facts: ModDeviceFacts, private val main: CoroutineDispatcher, private val dislikes: PlaybackDislikes
) {
    val shownText = MutableStateFlow<ModShownText?>(null)

    suspend fun follow(): Unit = coroutineScope {
        launch { manager.whileWanted(ModHook.QueueEnding) { extendQueue() } }
        launch { manager.whileAnswered(ModHook.NotificationText) { writeNowPlayingText() } }
    }

    private suspend fun awaitPlaying() = player.state.first { it.status == PlaybackStatus.PLAYING }

    /** 放到最后一首时就问，等放完再问会断开。每次放到结尾只问一次，用户自己加了歌或者打开循环就不用问了 */
    private suspend fun extendQueue() {
        // 名单里的歌接上去也会被跳过，所以不要。同一首歌上问几次，每个条目都只算跳过一次
        val counted = HashSet<DislikeEntryRevision>()
        var countedAt: String? = null
        // 把后面的歌都标成不喜欢，也就放到结尾了
        val endings = combine(player.state.map { it.queue }, dislikes.blocked) { queue, _ -> queue to (player.songAhead(queue) == null) }
        endings.distinctUntilChanged { (old, wasLast), (new, isLast) ->
            old.songs === new.songs && old.current?.key == new.current?.key && old.repeat == new.repeat && wasLast == isLast
        }.collectLatest { (queue) ->
            val song = queue.current ?: return@collectLatest
            if (countedAt != song.key) counted.clear()
            countedAt = song.key
            awaitPlaying()
            delay(ENDING_SETTLE_MILLIS)
            var waiting = emptyList<Song>()
            while (isEnding(queue)) {
                // 问的这段时间里也可能有放出来的，所以先记下还拦着的
                waiting = waiting.filter(dislikes::blocks)
                val answer = songs.songs(newSongs(songs.items(queue.songs), playback.more(songs.item(song), queue.songs.size)))
                val screening = dislikes.screen()
                val (more, held) = answer.partition(screening::allows)
                if (!isEnding(queue)) return@collectLatest
                screening.countOnce(counted)
                dislikes.accept(screening, more)
                if (more.isNotEmpty()) return@collectLatest withContext(main) { player.append(more) }
                // 之前拦下的还留着，这次没答到的也一样。其中有放出来的，同一首歌上也值得再问一次
                waiting = (held + waiting).distinctBy { it.key }
                if (waiting.isEmpty()) return@collectLatest
                dislikes.awaitRelease(waiting)
            }
        }
    }

    /** 队列是大家的，或者用户定了放完就停时，都不替他接着放 */
    private suspend fun isEnding(asked: PlayQueue): Boolean = withContext(main) {
        val state = player.current
        state.queue.songs === asked.songs && state.queue.current != null && player.songAhead(state.queue) == null && state.queue.repeat == RepeatMode.OFF &&
            !player.isShared && !state.sleepAtQueueEnd
    }

    private suspend fun writeNowPlayingText() {
        try {
            combine(
                player.state.map { it.song }.distinctUntilChangedBy { it?.key }, lines.sung(), facts.output.map { it ?: ModOutput.Other }.distinctUntilChanged(),
                ::Triple
            ).collectLatest { (song, line, output) ->
                if (song == null) return@collectLatest
                awaitPlaying()
                shownText.value = playback.shownText(songs.item(song), line?.takeIf { it.first == song.key }?.second, output)
                    ?.let { ModShownText(song.key, it.title, it.subtitle) }
            }
        } finally {
            shownText.value = null
        }
    }
}
