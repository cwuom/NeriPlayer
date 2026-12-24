package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.SongRecord
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.NeteaseEncyclopedia
import moe.ouom.neriplayer.kmp.netease.SongEncyclopedia
import moe.ouom.neriplayer.kmp.playback.PlayerController

/** 围绕一首歌的资料：百科、自己的收听记录、手动改过的信息 */
class SongDetails internal constructor(
    private val encyclopedia: NeteaseEncyclopedia,
    private val statistics: ListeningStore,
    private val edits: SongEditStore,
    private val player: PlayerController,
    private val mainDispatcher: CoroutineDispatcher
) {
    /** 只有网易云的歌有百科；没收录时返回空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun encyclopedia(song: Song): SongEncyclopedia? = guarded {
        if (song.platform != Platform.NETEASE) null else withContext(Dispatchers.Default) { encyclopedia.load(song.id) }
    }

    /** 没听过时返回空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun record(song: Song): SongRecord? = guarded { statistics.record(song) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun edit(song: Song): SongEdit? = guarded { edits.edit(song.key) }

    /** 改之前的歌名、歌手和封面 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun original(song: Song): Song = guarded { edits.original(song) }

    /** 正在播放的队列、歌单和历史里的同一首歌一起改；全部传空就是恢复原样 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun save(song: Song, edit: SongEdit): Song = guarded {
        edits.save(song, edit).also { updated -> withContext(mainDispatcher) { player.updateSong(updated) } }
    }
}
