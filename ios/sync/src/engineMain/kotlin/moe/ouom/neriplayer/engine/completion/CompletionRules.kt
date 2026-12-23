package moe.ouom.neriplayer.engine.completion

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.ui.screen.playlist.completion.PlaylistCurationSongs
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionFilter
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionItem
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionOptions
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPhase
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionSession
import moe.ouom.neriplayer.ui.screen.playlist.completion.countIn
import moe.ouom.neriplayer.ui.screen.playlist.completion.finishedCovers
import moe.ouom.neriplayer.ui.screen.playlist.completion.fitting
import moe.ouom.neriplayer.ui.screen.playlist.completion.inScope
import moe.ouom.neriplayer.ui.screen.playlist.completion.isVideoSong
import moe.ouom.neriplayer.ui.screen.playlist.completion.itemsIn
import moe.ouom.neriplayer.ui.screen.playlist.completion.matches
import moe.ouom.neriplayer.ui.screen.playlist.completion.shownConfidence
import moe.ouom.neriplayer.ui.screen.playlist.completion.worksOn
import moe.ouom.neriplayer.ui.screen.playlist.curation.clampLocalCurationParallelism

/** 安卓只给自己模块用的规则，从这里转给 iOS */
object CompletionRules {
    val defaults = SongCompletionOptions()

    fun parallelism(songs: Int): Int = clampLocalCurationParallelism(songs)

    /** 能补全的在线歌曲：本地文件、音乐服务器和模组的歌都不在内 */
    fun online(songs: List<SongItem>): List<SongItem> = PlaylistCurationSongs(songs).online

    fun isVideo(song: SongItem): Boolean = song.isVideoSong()
    fun fitting(options: SongCompletionOptions, songs: List<SongItem>): SongCompletionOptions = options.fitting(songs)

    /** 照这些选项会处理的歌 */
    fun chosen(options: SongCompletionOptions, songs: List<SongItem>): List<SongItem> = songs.inScope(options.scope)
    fun worksOn(options: SongCompletionOptions, songs: List<SongItem>): Boolean = options.worksOn(chosen(options, songs))

    fun items(session: SongCompletionSession, filter: SongCompletionFilter): List<SongCompletionItem> = session.itemsIn(filter)
    fun count(session: SongCompletionSession, filter: SongCompletionFilter): Int = session.countIn(filter)
    fun needsCheck(item: SongCompletionItem): Boolean = item.matches(SongCompletionFilter.ATTENTION)

    /** 找到的全都勾上了 */
    fun isAllSelected(session: SongCompletionSession): Boolean =
        session.items.none { it.phase == SongCompletionPhase.READY && it.selected != it.offered }

    /** 几部分里最没把握的那一个 */
    fun confidence(item: SongCompletionItem): EditableLyricMatchConfidence = item.shownConfidence()

    /** 做完以后摆出来的几张封面 */
    fun finishedCovers(items: List<SongCompletionItem>): List<String> = items.finishedCovers()
}
