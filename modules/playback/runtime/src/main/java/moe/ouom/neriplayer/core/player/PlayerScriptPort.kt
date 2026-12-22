package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.metadata.toOneFormatText
import moe.ouom.neriplayer.data.model.SongItem

/** 模组接口用到、界面用不到的几个操作 */
object PlayerScriptPort {
    val queueIndex: Int get() = PlayerManager.currentIndex

    /** 正在遥控局域网里另一台设备的队列，改动要等那边答复 */
    val queueIsRemote: Boolean get() = LanPlayerQueueBinding.state != null

    /** 直接设为指定的循环方式，已经是这种方式时什么也不做 */
    fun setRepeatMode(mode: Int) = PlayerManager.queueNavigation.setRepeatModeImpl(mode)

    /** 原文、翻译和罗马音，都是 LRC 文本，没有的是空字符串 */
    suspend fun lyricTexts(song: SongItem): List<String> = listOf(
        PlayerManager.getLyrics(song), PlayerManager.getTranslatedLyrics(song), PlayerManager.getRomanizedLyrics(song)
    ).map { it.toOneFormatText() }
}
