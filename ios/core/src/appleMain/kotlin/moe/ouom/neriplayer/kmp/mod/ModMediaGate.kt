@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package moe.ouom.neriplayer.kmp.mod

import java.net.SocketTimeoutException
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.mod.audio.ModFetch
import platform.Foundation.NSData
import platform.Foundation.create

enum class ModMediaEnd { COMPLETE, BROKEN, TIMED_OUT }

/** 一次取文件的进展，都在后台线程上回调。[finished] 之后不会再有别的 */
interface ModMediaReader {
    fun opened(status: Int, headers: Map<String, String>)
    /** 在这里等一等，就会收得慢一些 */
    fun received(data: NSData)
    fun finished(end: ModMediaEnd)
}

class ModMediaRequest internal constructor(private val fetch: ModFetch) {
    fun cancel() = fetch.close()
}

private val readers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private const val CHUNK_BYTES = 64 * 1024

/** 系统的播放器、封面和下载遇到模组给的地址，都转到这里来取 */
fun Mods.openMedia(url: String, headers: Map<String, String>, reader: ModMediaReader): ModMediaRequest {
    val fetch = files.fetch(url, headers)
    readers.launch {
        reader.finished(
            try {
                fetch.deliver(reader)
                ModMediaEnd.COMPLETE
            } catch (_: SocketTimeoutException) {
                ModMediaEnd.TIMED_OUT
            } catch (_: Exception) {
                // 内容是别人给的，怎么坏的都有。这里没有上一层了，漏出去整个应用都会退出
                ModMediaEnd.BROKEN
            }
        )
    }
    return ModMediaRequest(fetch)
}

private fun ModFetch.deliver(reader: ModMediaReader) = use {
    val head = open()
    reader.opened(head.status, head.headers)
    if (head.status >= 400) return@use
    val chunk = ByteArray(CHUNK_BYTES)
    while (true) {
        val count = read(chunk)
        if (count < 0) return@use
        if (count > 0) reader.received(chunk.usePinned { NSData.create(bytes = it.addressOf(0), length = count.convert()) })
    }
}
