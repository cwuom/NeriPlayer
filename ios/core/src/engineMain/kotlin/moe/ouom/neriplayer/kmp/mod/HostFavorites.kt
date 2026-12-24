package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.mod.source.ModFavorites

/** 「我喜欢的音乐」里模组平台的那些歌。没有音源要同步时不会走到这里，也就不会去读歌单 */
internal class HostFavorites(private val library: LibraryStore, private val songs: SongBridge, private val edits: LibraryEdits) : ModFavorites {
    /** 收藏没有变时交出去的是同一份，对账时才不用重新比 */
    private class Kept(val keys: Set<String>, val songs: List<SongItem>)

    @Volatile
    private var kept: Kept? = null

    /** 播放和下载也会让曲库的计数变，收藏本身变了才算 */
    override val changes: Flow<Any?> = library.revision.map { keys() }.distinctUntilChanged()

    override suspend fun current(): List<SongItem>? {
        val keys = keys() ?: return null
        kept?.takeIf { it.keys == keys }?.let { return it.songs }
        return quietly { library.playlistSongs(Database.FAVORITES_ID).filter { it.platform == Platform.MOD }.map(songs::look) }
            ?.also { kept = Kept(keys, it) }
    }

    override suspend fun add(songs: List<SongItem>) = set(songs, true)

    override suspend fun remove(songs: List<SongItem>) = set(songs, false)

    private suspend fun set(items: List<SongItem>, favorite: Boolean) = try {
        songs.songs(items).forEach { edits.setFavorite(it, favorite) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // 存不下时抛的不是 IOException，换成它，同步才知道这次没成，以后再试
        throw error as? IOException ?: IOException(error.message, error)
    }

    private suspend fun keys(): Set<String>? = quietly { library.favoriteKeys().filterTo(HashSet()) { it.startsWith(MOD_KEYS) } }

    /** 读不出来时是 null，不能当成一首都没有 */
    private suspend fun <T> quietly(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val MOD_KEYS = "mod:"
    }
}
