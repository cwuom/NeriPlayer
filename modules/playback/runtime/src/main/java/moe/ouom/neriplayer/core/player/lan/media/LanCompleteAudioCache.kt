package moe.ouom.neriplayer.core.player.lan.media

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.lanltw.media.LanMediaFileLease

/** fetch 必须校验完整文件的长度和 SHA-256，同一身份的定位只复用私有文件 */
internal class LanCompleteAudioCache {
    private data class Ready(val identity: LanFileResource, val file: File, val modified: Long, val release: () -> Unit)
    private var ready: Ready? = null
    private var generation = 0L
    private val mutex = Mutex()

    suspend fun obtain(source: LanStreamResource, borrow: () -> LanMediaFileLease? = { null },
        fetch: suspend (LanFileResource) -> File): File = mutex.withLock {
        checkNotNull(obtainLocked(source, borrow, fetch))
    }

    suspend fun borrow(source: LanStreamResource, acquire: () -> LanMediaFileLease?): File? = mutex.withLock {
        obtainLocked(source, acquire) { null }
    }

    private suspend fun obtainLocked(source: LanStreamResource, borrow: () -> LanMediaFileLease?,
        fetch: suspend (LanFileResource) -> File?): File? {
        val identity = source.completeFile() ?: error("AUDIO_CONTENT")
        val cached = ready
        if (cached != null && cached.identity == identity && cached.file.isFile &&
            cached.file.length() == identity.byteLength && cached.file.lastModified() == cached.modified) return cached.file
        val ticket = generation
        val lease = borrow()
        val file = lease?.file ?: fetch(identity) ?: return null
        val release = lease?.let { it::close } ?: { file.delete(); Unit }
        var retained = false
        try {
            currentCoroutineContext().ensureActive()
            if (ticket != generation) throw CancellationException("LAN audio changed")
            check(file.isFile && file.length() == identity.byteLength &&
                (lease == null || lease.byteLength == identity.byteLength)) { "AUDIO_CONTENT" }
            ready?.release?.invoke()
            ready = Ready(identity, file, file.lastModified(), release)
            retained = true
            return file
        } finally {
            if (!retained) release()
        }
    }

    fun clear() {
        generation++
        ready?.release?.invoke()
        ready = null
    }
}
