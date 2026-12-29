package moe.ouom.neriplayer.core.player

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.host.withSavedInfo
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lyrics.output.PlayingLyricLine
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.QueueRepeatMode
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText

/**
 * 队列里的一首歌，和它排在哪里。同一首歌可以排好几次
 *
 * 局域网的房间给每一项都编了号，怎样重排都不变，就是 [entryId]；自己的队列没有编号，只有 [index]。
 * 正在放的歌和队列对不上的那一会儿两个都是 null，说不准是哪一次
 */
class QueuedSong(val song: SongItem, val index: Int?, val entryId: String?)

/** 模组接口用到、界面用不到的几个操作 */
object PlayerScriptPort {
    private val ends = MutableSharedFlow<SongItem>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 自己放到结尾的歌，单曲循环的每一遍都算，手动切歌不算 */
    val completedSongs: SharedFlow<SongItem> = ends.asSharedFlow()

    internal fun onSongCompleted(song: SongItem?) {
        if (song != null) ends.tryEmit(song)
    }

    /** 用户在设置里给模组换了音质。正在放的是它的歌而且用的档位变了，就马上换过去 */
    fun modQualityChanged() = PlayerManager.scheduleQualityRefresh(PlaybackAudioSource.MOD, "mod_quality_changed")

    val queueIndex: Int get() = PlayerManager.currentIndex

    val queueIndexFlow: StateFlow<Int> get() = PlayerManager.queueStore.currentIndexFlow

    /** 队列里这一首后面真正会放的那一首，「不喜欢」名单里的不算。后面没有要放的了是 null，不管循环播放 */
    val songAhead: SongItem? get() = songAfterThis(QueueRepeatMode.OFF)

    private fun songAfterThis(repeatMode: Int): SongItem? {
        val queue = PlayerManager.currentQueueFlow.value
        return PlayerQueueNavigationOwner.nextStep(queue.size, queueIndex, repeatMode, force = false, skips = queueSkipsIn(queue))
            ?.let { queue.getOrNull(it.index) }
    }

    /** 现在是哪一首 */
    val songKey: String? get() = PlayerManager.currentSongFlow.value?.stableKey()

    /** 还在放 [queue] 里的 [song]。换了歌或者换了队列，为它们问来的回答就作废了 */
    fun isStillOn(song: SongItem, queue: List<SongItem>): Boolean =
        songKey == song.stableKey() && PlayerManager.currentQueueFlow.value == queue

    /** 正在和别人一起听。队列是大家的，模组不该替所有人决定 */
    val queueIsShared: Boolean get() = LanPlaybackBinding.active || PlayerManager.isListenTogetherActive()

    /** 现在能不能往后或往前切一首。遥控别的设备时队列在那边，当作能切 */
    fun canStep(forward: Boolean): Boolean {
        if (queueIsRemote) return true
        val queue = PlayerManager.currentQueueFlow.value
        val repeat = PlayerManager.repeatModeFlow.value
        val target = if (forward) {
            PlayerQueueNavigationOwner.nextStep(queue.size, queueIndex, repeat, force = false, skips = queueSkipsIn(queue))?.index
        } else {
            PlayerQueueNavigationOwner.previousIndex(queue.size, queueIndex, repeat, queueSkipsIn(queue))
        }
        return queue.size > 1 && target != null && target != queueIndex
    }

    /**
     * 往那一边切真的会换到一首歌。[canStep] 在房间里一律当作能切，这里照房间的队列算，在两头再切会让整个房间暂停；
     * 房主不在，或者不让成员控制时也切不了
     */
    fun hasSongTowards(forward: Boolean): Boolean =
        (LanPlayerQueueBinding.hasStep(forward) ?: canStep(forward)) && !PlayerManager.isLocalRoomControlRestricted()

    /**
     * 离 [song] 有 [distance] 首的地方真的有歌
     *
     * 歌还没换过来时又拖了一次，要去的地方离正在放的不止一首，只看旁边有没有歌会拖过头
     */
    fun hasSongBeside(song: SongItem, distance: Int): Boolean {
        val index = indexOf(song) ?: return hasSongTowards(distance > 0)
        val queue = PlayerManager.currentQueueFlow.value
        return PlayerQueueNavigationOwner.hasSongBeside(queue.size, index, distance, PlayerManager.repeatModeFlow.value, queueSkipsIn(queue)) &&
            !PlayerManager.isLocalRoomControlRestricted()
    }

    /** 和 [songBeside] 一样，另外说出它排在哪里。[distance] 是 0 时就是 [song] 自己 */
    fun queuedBeside(song: SongItem, distance: Int): QueuedSong? {
        val from = indexOf(song) ?: return null
        val index = (if (distance == 0) from else indexBeside(from, distance)) ?: return null
        val found = PlayerManager.currentQueueFlow.value.getOrNull(index) ?: return null
        return if (from == queueIndex) QueuedSong(found, index, LanPlayerQueueBinding.occurrenceId(index, found)) else QueuedSong(found, null, null)
    }

    /** 和 [song] 隔着 [distance] 首的那一首，正数往后。没有，或者现在还不知道是哪一首时是 null */
    fun songBeside(song: SongItem, distance: Int): SongItem? {
        val index = indexOf(song) ?: return null
        return indexBeside(index, distance)?.let(PlayerManager.currentQueueFlow.value::getOrNull)
    }

    /**
     * 在房间里换到 [songBeside] 说的那一首，那边没有歌就不换。不在房间里，或者队列里找不到 [song] 时返回 false，照平常的上一首、下一首切
     *
     * 房间的队列别人随时会改，只说往哪边切的话，房主那边可能换成没有露出来过的歌，到头了还会让所有人暂停。
     * 所以说清楚要哪一首，它已经不在队列里时房主不会换
     */
    fun pickInRoom(song: SongItem, distance: Int): Boolean {
        val from = indexOf(song)
        if (!queueIsRemote || from == null) return false
        val index = indexBeside(from, distance) ?: return true
        return LanPlaybackBinding.playlist(PlayerManager.currentQueueFlow.value, index, PlaybackCommandSource.LOCAL, fromCurrentQueue = true)
    }

    /** 同一首歌排了几次时，先认正在放的那一次 */
    private fun indexOf(song: SongItem): Int? {
        val queue = PlayerManager.currentQueueFlow.value
        return queueIndex.takeIf { queue.getOrNull(it)?.sameIdentityAs(song) == true }
            ?: queue.indexOfFirst { it.sameIdentityAs(song) }.takeIf { it >= 0 }
    }

    private fun indexBeside(index: Int, distance: Int): Int? {
        val queue = PlayerManager.currentQueueFlow.value
        // 房间的队列绕回开头时不会重新洗牌，知道是哪一首
        val reshuffles = PlayerManager.shuffleModeFlow.value && !queueIsRemote
        return PlayerQueueNavigationOwner.indexBeside(
            queue.size, index, distance, PlayerManager.repeatModeFlow.value, reshuffles, queueSkipsIn(queue)
        )
    }

    /** 正在唱的一行，先用 [provideLyricLines] 打开才有内容 */
    val lyricLine: StateFlow<PlayingLyricLine?> get() = PlayerManager.externalLyricOutput.modLyricLines.line

    private var lineReaders = 0

    /**
     * 只有真的有模组要逐行歌词时才打开，打开后会加载歌词，并在每次换行时刷新一次进度。几处一起用时，最后一处关掉才停
     *
     * 一处关、一处开可能同时发生。数完马上告诉歌词那边，中间不能插进别的，不然最后留下的可能是“不要了”
     */
    @Synchronized
    fun provideLyricLines(wanted: Boolean) {
        lineReaders += if (wanted) 1 else -1
        PlayerManager.externalLyricOutput.provideLinesToMods(lineReaders > 0)
    }

    /**
     * 整个队列换成 [wanted]，正在播放的歌不断
     *
     * 队列已经不是 [expected]，或者模组还在想的时候开始和别人一起听了，都不动，返回 false
     */
    fun rearrangeQueue(expected: List<SongItem>, wanted: List<SongItem>): Boolean =
        !queueIsShared && PlayerManager.queueCommands.rearrangeQueueImpl(expected, wanted)

    /** [song] 排在下一首。[after] 已经放完，或者模组还在想的时候开始和别人一起听了，都不动，返回 false */
    fun insertNext(after: SongItem, song: SongItem): Boolean {
        if (queueIsShared || PlayerManager.currentSongFlow.value?.sameIdentityAs(after) != true) return false
        PlayerManager.addToQueueNext(song)
        return true
    }

    /** 按原来的先后加进队列，返回加了几首，房间没收的不算。一次交出去，不要一首一首地加：旧版主控会被占住很久 */
    fun enqueue(songs: List<SongItem>, next: Boolean): Int = songs.singleOrNull()?.let { enqueueOne(it, next) }
        ?: (if (next) PlayerManager.addToQueueNext(songs) else PlayerManager.addToQueueEnd(songs)).queued

    /**
     * 只有一首时和界面上点一首歌一样：在播的歌排了几次时挪没在播的那份，一次加很多首时它的每一份都不动
     *
     * 房间不让改队列时什么也不做也不报错，只能看队列变了没有。别的设备上的队列要过一会儿才变
     */
    private fun enqueueOne(song: SongItem, next: Boolean): Int {
        val before = PlayerManager.currentQueueFlow.value
        if (next) PlayerManager.addToQueueNext(song) else PlayerManager.addToQueueEnd(song)
        return if (queueIsRemote || PlayerManager.currentQueueFlow.value !== before) 1 else 0
    }

    /**
     * 从 [index] 开始放 [songs]，真的要放之前调用 [onStarting]。房间不让换歌、交给了别的设备时不调用，要先确认音量时等确认了才调用
     */
    fun startQueue(songs: List<SongItem>, index: Int, onStarting: () -> Unit) {
        PlayerManager.playbackStartCommands.playPlaylistImpl(songs.withSavedInfo(), index, onStarting = onStarting)
    }

    /** 队列里这首歌的歌名、歌手和封面显示成 [shown] 的样子。只拿来显示，保存时仍是原来的，见 [SongLabels] */
    fun relabel(song: SongItem, shown: SongItem) = keepingNextInSight {
        val after = PlayerManager.updateQueuedSong(song) { queued ->
            SongLabels.remember(queued, queued.copy(name = shown.name, artist = shown.artist, coverUrl = shown.coverUrl))
        }
        if (after != null && PlayerManager.currentSongFlow.value?.sameIdentityAs(after) == true) PlayerManager.setCurrentSongForPlayback(after)
    }

    /** 队列里的歌都换成 [before] 给出的样子，不用换的它原样返回 */
    fun restoreLabels(before: (SongItem) -> SongItem) = keepingNextInSight {
        PlayerManager.queueStore.projectSongs { songs ->
            val restored = songs.map(before)
            if (restored.indices.all { restored[it] === songs[it] }) songs else restored
        }
        val current = PlayerManager.currentSongFlow.value
        val restored = current?.let(before)
        if (restored !== current) PlayerManager.setCurrentSongForPlayback(restored)
    }

    /** 歌手名改了，「不喜欢」的歌手可能就对上了，下一首跟着换。预取和投屏预排的还是原来那首，要重新对准 */
    private inline fun keepingNextInSight(change: () -> Unit) {
        // 列表循环放到结尾时，预排的是绕回去的那一首
        val before = songAfterThis(PlayerManager.repeatModeFlow.value)?.stableKey()
        change()
        if (songAfterThis(PlayerManager.repeatModeFlow.value)?.stableKey() != before) PlaybackDislikes.installed?.onBlockingChanged?.invoke(true)
    }

    /** 正在遥控局域网里另一台设备的队列，改动要等那边答复 */
    val queueIsRemote: Boolean get() = LanPlayerQueueBinding.state != null

    /** 直接设为指定的循环方式，已经是这种方式时什么也不做 */
    fun setRepeatMode(mode: Int) = PlayerManager.queueNavigation.setRepeatModeImpl(mode)

    /** 随机和循环一起换，null 的不变。房间里合成一次提交，中间断了线也不会让大家停在谁都没有选过的方式上 */
    fun setModes(repeatMode: Int?, shuffleEnabled: Boolean?) {
        if (shuffleEnabled != null) PlayerManager.eventChannels.noteShuffleChoice(shuffleEnabled, PlaybackCommandSource.LOCAL)
        if (LanPlayerQueueBinding.modes(repeatMode, shuffleEnabled, PlaybackCommandSource.LOCAL)) return
        if (shuffleEnabled != null) PlayerManager.setShuffle(shuffleEnabled)
        if (repeatMode != null) setRepeatMode(repeatMode)
    }

    /** 原文、翻译和罗马音，都是逐行的 LRC 文本，没有的是空字符串 */
    suspend fun lyricTexts(song: SongItem): List<String> {
        val original = PlayerManager.getLyrics(song)
        val romanized = PlayerManager.lyricsLoader.getRomanizedLyrics(song) { original }
        return listOf(original, PlayerManager.getTranslatedLyrics(song), romanized).map(::lineLyrics)
    }
}

/** 逐字的时间不写出来，不然整首会变成另一种格式 */
internal fun lineLyrics(lines: List<LyricEntry>): String = lines.map { it.copy(words = null) }.toEditableLyricsText()
