package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.kmp.library.LibraryBackup
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibrarySync
import moe.ouom.neriplayer.kmp.library.RestoreReport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded

/** 把曲库写成一个文件，或者从文件里恢复 */
class LibraryArchive internal constructor(private val context: LibraryContext, config: CoreConfig, hasSynced: () -> Boolean, private val onRestored: suspend () -> Unit) {
    private val backup by lazy { LibraryBackup(context, LibrarySync(context, SyncEngine.datasetStore("${config.syncCachePath}/backup"), config.deviceName), hasSynced) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun export(path: String) = guarded { withContext(Dispatchers.Default) { backup.write(path) } }

    /** 不是 NeriPlayer 的歌单备份时返回 null */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun restore(path: String): RestoreReport? = guarded {
        val before = context.revision.value
        try {
            withContext(Dispatchers.Default) { backup.restore(path) }?.also { onRestored() }
        } catch (error: Exception) {
            // 歌单已经恢复，后面的统计没写成，内存里的名单照样要跟上
            if (context.revision.value != before) withContext(NonCancellable) { runCatching { onRestored() } }
            throw error
        }
    }
}
