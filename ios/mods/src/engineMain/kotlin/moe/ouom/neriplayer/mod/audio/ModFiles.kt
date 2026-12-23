package moe.ouom.neriplayer.mod.audio

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource

/**
 * 替模组取歌曲文件和封面的唯一出口
 *
 * 系统的网络栈不告诉应用实际连到了哪台机器，核对不了局域网和跳转，所以带模组标识的地址都从这里走，
 * 由和安卓同一份的 [ModMedia] 逐跳核对。这个客户端里没有应用的 Cookie
 */
class ModFiles(private val manager: ModManager, media: ModMedia, private val dispatcher: CoroutineDispatcher) {
    private val client = OkHttpClient.Builder().readTimeout(IDLE_SECONDS, TimeUnit.SECONDS)
        .addInterceptor(media).addNetworkInterceptor(media.connections).build()

    /** 播放器和下载只拿一个地址，同一个文件的其他地址记在这里，取不到时换着试 */
    private val spares = object : LinkedHashMap<String, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, List<String>>) = size > MAX_FILES
    }

    fun remember(url: String, others: List<String>) {
        synchronized(spares) { if (others.isEmpty()) spares.remove(url) else spares[url] = others }
    }

    fun fetch(url: String, headers: Map<String, String>): ModFetch =
        ModFetch(client, dispatcher, listOf(url) + synchronized(spares) { spares[url] }.orEmpty(), headers, ::note)

    private fun note(mark: String, message: String) = manager.logs.append(mark.substringAfter('='), 'w', "media was not loaded: $message")

    companion object {
        private const val MAX_FILES = 64
        private const val IDLE_SECONDS = 20L
        internal const val LIST_MARK = "neri-mod-list="

        /** 是不是模组给的地址。地址的片段由核对过的那一步写上，见 [ModMedia] */
        fun isOwned(url: String): Boolean = url.substringAfter('#', "").let { it.startsWith("neri-mod=") || it.startsWith(LIST_MARK) }
    }
}

/** 取一个文件：先 [open]，再一直 [read] 到返回 -1。不要了随时 [close]，可以从别的线程来关 */
class ModFetch internal constructor(
    private val client: OkHttpClient, private val dispatcher: CoroutineDispatcher, private val addresses: List<String>,
    private val headers: Map<String, String>, private val note: (String, String) -> Unit
) : Closeable {
    class Head(val status: Int, val headers: Map<String, String>)

    private val calls = HashSet<Call>()
    private var isClosed = false
    private var body: BufferedSource? = null
    @Volatile private var list: JoinedPlaylist? = null

    /** 前一个地址取不到就换下一个，都不行时说第一个的原因 */
    fun open(): Head {
        var refusal: Head? = null
        var failure: IOException? = null
        for (address in addresses) {
            try {
                val head = attempt(address)
                if (head.status < 400) return head
                if (failure == null && refusal == null) refusal = head
            } catch (error: IOException) {
                if (synchronized(calls) { isClosed }) throw error
                if (failure == null && refusal == null) failure = error
            }
        }
        return refusal ?: throw checkNotNull(failure)
    }

    /** 不在模组范围里的、接不起来的，再试也一样，说成服务器的回绝，播放器和下载就不会反复来要 */
    private fun attempt(address: String): Head {
        val url = address.toHttpUrlOrNull() ?: throw IOException("not an http(s) url")
        val mark = url.fragment.orEmpty()
        return try {
            if (mark.startsWith(ModFiles.LIST_MARK)) openList(url) else openFile(url)
        } catch (_: ModDeniedException) {
            Head(403, emptyMap())
        } catch (error: UnplayableListException) {
            note(mark, error.message.orEmpty())
            Head(415, emptyMap())
        }
    }

    private fun openFile(url: HttpUrl): Head {
        val response = load(url, headers)
        if (response.isSuccessful) body = response.body.source() else response.close()
        return Head(response.code, response.headers.names().associateWith { response.header(it).orEmpty() })
    }

    private fun openList(url: HttpUrl): Head {
        val list = JoinedPlaylist(url, dispatcher) { address, range ->
            load(address, if (range == null) emptyMap() else mapOf("Range" to "bytes=${range.first}-${range.last}"))
        }
        this.list = list
        return Head(200, mapOf("Content-Type" to list.open()))
    }

    private fun load(url: HttpUrl, headers: Map<String, String>): Response {
        val call = client.newCall(Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.build())
        synchronized(calls) {
            if (isClosed) throw IOException("Canceled")
            calls += call
        }
        return call.execute()
    }

    fun read(chunk: ByteArray): Int {
        val list = list ?: return checkNotNull(body) { "not open" }.read(chunk)
        return list.read(chunk)
    }

    override fun close() {
        val running = synchronized(calls) {
            isClosed = true
            calls.toList()
        }
        running.forEach(Call::cancel)
        list?.close()
    }
}

internal fun Buffer.readInto(chunk: ByteArray): Int = read(chunk, 0, chunk.size)
