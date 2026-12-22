package moe.ouom.neriplayer.core.player

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lyrics.output.PlayingLyricLine
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.metadata.toOneFormatText
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem

/** 模组接口用到、界面用不到的几个操作 */
object PlayerScriptPort {
    private val ends = MutableSharedFlow<SongItem>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 自己放到结尾的歌，单曲循环的每一遍都算，手动切歌不算 */
    val completedSongs: SharedFlow<SongItem> = ends.asSharedFlow()

    internal fun onSongCompleted(song: SongItem?) {
        if (song != null) ends.tryEmit(song)
    }

    val queueIndex: Int get() = PlayerManager.currentIndex

    /** 正在和别人一起听。队列是大家的，模组不该替所有人决定 */
    val queueIsShared: Boolean get() = LanPlaybackBinding.active || PlayerManager.isListenTogetherActive()

    /** 正在唱的一行，先用 [provideLyricLines] 打开才有内容 */
    val lyricLine: StateFlow<PlayingLyricLine?> get() = PlayerManager.externalLyricOutput.modLyricLines.line

    /** 只有真的有模组要逐行歌词时才打开，打开后会加载歌词，并在每次换行时刷新一次进度 */
    fun provideLyricLines(wanted: Boolean) = PlayerManager.externalLyricOutput.provideLinesToMods(wanted)

    /** 整个队列换成 [wanted]，正在播放的歌不断。队列已经不是 [expected] 时不动，返回 false */
    fun rearrangeQueue(expected: List<SongItem>, wanted: List<SongItem>): Boolean =
        PlayerManager.queueCommands.rearrangeQueueImpl(expected, wanted)

    /**
     * 改队列里这首歌显示的歌名、歌手和封面，返回改之前的样子，队列里没有这首歌时返回 null
     *
     * 只改播放队列，歌单和收藏里存的不动
     */
    fun relabel(song: SongItem, name: String, artist: String, coverUrl: String?): SongItem? {
        var before: SongItem? = null
        val after = PlayerManager.updateQueuedSong(song) { queued ->
            before = queued
            queued.copy(name = name, artist = artist, coverUrl = coverUrl)
        } ?: return null
        if (PlayerManager.currentSongFlow.value?.sameIdentityAs(after) == true) PlayerManager.setCurrentSongForPlayback(after)
        return before
    }

    /** 正在遥控局域网里另一台设备的队列，改动要等那边答复 */
    val queueIsRemote: Boolean get() = LanPlayerQueueBinding.state != null

    /** 直接设为指定的循环方式，已经是这种方式时什么也不做 */
    fun setRepeatMode(mode: Int) = PlayerManager.queueNavigation.setRepeatModeImpl(mode)

    /** 原文、翻译和罗马音，都是 LRC 文本，没有的是空字符串 */
    suspend fun lyricTexts(song: SongItem): List<String> = listOf(
        PlayerManager.getLyrics(song), PlayerManager.getTranslatedLyrics(song), PlayerManager.getRomanizedLyrics(song)
    ).map { it.toOneFormatText() }
}
