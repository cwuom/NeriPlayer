package moe.ouom.neriplayer.ui.playback

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

// 文件迁移后可能只有本地来源键相同，标题和封面更新则无需重新定位
@ConsistentCopyVisibility
internal data class SongIdentityLookup private constructor(
    private val identities: Set<SongIdentity>,
    private val localSourceKeys: Set<String>
) {
    fun contains(song: SongItem): Boolean {
        if (identities.isEmpty()) return false
        if (song.identity() in identities) return true
        return localSourceKeys.isNotEmpty() &&
            LocalSongSupport.localDuplicateKeys(song).any(localSourceKeys::contains)
    }

    fun firstIndexIn(songs: List<SongItem>, job: Job? = null): Int {
        if (identities.isEmpty()) return -1
        val rows = songs.listIterator()
        while (rows.hasNext()) {
            job?.ensureActive()
            if (contains(rows.next())) return rows.previousIndex()
        }
        return -1
    }

    companion object {
        private val Empty = SongIdentityLookup(emptySet(), emptySet())

        fun forSong(song: SongItem?): SongIdentityLookup = if (song == null) Empty else {
            SongIdentityLookup(setOf(song.identity()), LocalSongSupport.localDuplicateKeys(song))
        }

        fun forSongs(songs: List<SongItem>): SongIdentityLookup {
            val identities = HashSet<SongIdentity>(songs.size)
            val localSourceKeys = HashSet<String>()
            songs.forEach { song ->
                identities += song.identity()
                localSourceKeys += LocalSongSupport.localDuplicateKeys(song)
            }
            return SongIdentityLookup(identities, localSourceKeys)
        }
    }
}

@Composable
internal fun rememberPlayingSongLookup(song: SongItem?): SongIdentityLookup =
    remember(song) { SongIdentityLookup.forSong(song) }

@Composable
internal fun SongIdentityLookup.rememberFirstIndexIn(songs: List<SongItem>): Int =
    remember(songs, this) { firstIndexIn(songs) }
