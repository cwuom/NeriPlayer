package moe.ouom.neriplayer.core.player.persistence.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class SongMetadataMutations {
    private val songMetadataMutationMutex = Mutex()

    internal suspend fun <T> runSongMetadataMutation(block: suspend () -> T): T {
        return withContext(Dispatchers.IO) {
            songMetadataMutationMutex.withLock { block() }
        }
    }
}
