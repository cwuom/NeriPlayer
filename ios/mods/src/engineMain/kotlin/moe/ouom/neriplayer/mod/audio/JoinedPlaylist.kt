package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import okhttp3.HttpUrl
import okhttp3.Response
import okio.Buffer

/** 这份播放列表接不成一首歌，换多少次都一样 */
internal class UnplayableListException(message: String) : IOException(message)

/**
 * 把播放列表列出的分片接成一个文件
 *
 * 系统播放器放播放列表时自己去连分片所在的服务器，它们在不在模组能去的范围里就没有人核对了，所以一个个取来接好再给它。
 * 装在 TS 里的只留下声音，直接接起来的 TS 系统不会放
 */
internal class JoinedPlaylist(
    private val url: HttpUrl, private val dispatcher: CoroutineDispatcher, private val load: (HttpUrl, LongRange?) -> Response
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val keys = HashMap<HttpUrl, ByteArray>()
    private val keyLock = Mutex()
    private val ahead = ArrayDeque<Deferred<ByteArray>>()
    private var parts: Iterator<HlsPart> = emptyList<HlsPart>().iterator()
    private val ready = Buffer()
    private val transport = TransportAudio()

    /** 返回接好以后是什么类型的文件 */
    fun open(): String {
        parts = media(url, depth = 0).parts.iterator()
        if (!advance()) throw UnplayableListException("the playlist is empty")
        return kindOf(ready.peek().readByteArray(minOf(ready.size, 12)))
    }

    fun read(chunk: ByteArray): Int {
        while (ready.size == 0L) if (!advance()) return -1
        return ready.readInto(chunk)
    }

    fun close() = scope.cancel()

    /** 列表里可能又是列表，按不同码率或者声音画面分开列 */
    private fun media(url: HttpUrl, depth: Int): HlsPlaylist {
        val (text, base) = load(url, null).use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val source = response.body.source()
            if (source.request(MAX_LIST_BYTES + 1)) throw UnplayableListException("the playlist is too large")
            // 跳转过的以最后的地址为准，分片都相对它来写
            source.readUtf8() to response.request.url
        }
        val list = HlsPlaylist.parse(text) { link -> base.resolve(link)?.newBuilder()?.fragment(this.url.fragment)?.build() }
        val inner = list.inner ?: return list
        if (depth >= 2) throw UnplayableListException("playlists are nested too deeply")
        return media(inner, depth + 1)
    }

    private fun advance(): Boolean {
        while (ahead.size < AHEAD && parts.hasNext()) ahead += parts.next().let { part -> scope.async { patiently { fetch(part) } } }
        val next = ahead.removeFirstOrNull() ?: return false
        val bytes = try {
            runBlocking { next.await() }
        } catch (_: CancellationException) {
            throw IOException("Canceled")
        }
        ready.write(if (transport.accepts(bytes)) transport.extract(bytes) else bytes)
        return true
    }

    private suspend fun <T> patiently(action: suspend () -> T): T {
        repeat(RETRIES) { round ->
            try {
                return action()
            } catch (error: IOException) {
                if (error is ModDeniedException || error is UnplayableListException) throw error
            }
            delay(400L shl round)
        }
        return action()
    }

    private suspend fun fetch(part: HlsPart): ByteArray {
        val bytes = bytes(part.url, part.range)
        val key = part.key ?: return withoutTag(bytes)
        val secret = keyLock.withLock { keys[key.url] ?: bytes(key.url, null).also { keys[key.url] = it } }
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(key.iv))
            withoutTag(cipher.doFinal(bytes))
        } catch (error: GeneralSecurityException) {
            throw UnplayableListException("a segment cannot be decrypted: ${error.message}")
        }
    }

    private fun bytes(url: HttpUrl, range: LongRange?): ByteArray = load(url, range).use { response ->
        if (!response.isSuccessful) throw if (response.code in 400..499) UnplayableListException("a segment is missing: HTTP ${response.code}") else IOException("HTTP ${response.code}")
        val source = response.body.source()
        // 不认区间的服务器会从头发，前面的跳过
        if (range != null && response.code != 206) source.skip(range.first)
        val limit = range?.let { it.last - it.first + 1 } ?: MAX_PART_BYTES
        if (range != null) return source.readByteArray(limit)
        if (source.request(limit + 1)) throw UnplayableListException("a segment is too large")
        source.readByteArray()
    }

    /** 每个分片开头都有一段 ID3 写着时间，接在一起以后夹在声音中间 */
    private fun withoutTag(bytes: ByteArray): ByteArray {
        if (bytes.size < 10 || bytes.decodeToString(0, 3) != "ID3") return bytes
        val size = (6..9).fold(0) { sum, index -> (sum shl 7) or (bytes[index].toInt() and 0x7f) }
        val footer = if (bytes[3].toInt() == 4 && bytes[5].toInt() and 0x10 != 0) 10 else 0
        return bytes.copyOfRange(minOf(bytes.size, 10 + size + footer), bytes.size)
    }

    private fun kindOf(start: ByteArray): String {
        fun word(at: Int) = if (start.size >= at + 4) start.copyOfRange(at, at + 4).map { Char(it.toInt() and 0xff) }.joinToString("") else ""
        val second = start.getOrElse(1) { 0 }.toInt() and 0xff
        return when {
            word(4) in setOf("ftyp", "styp", "moof", "moov") -> "audio/mp4"
            word(0) == "fLaC" -> "audio/flac"
            start.firstOrNull() == 0xff.toByte() && second and 0xf6 == 0xf0 -> "audio/aac"
            start.firstOrNull() == 0xff.toByte() && second and 0xe0 == 0xe0 -> "audio/mpeg"
            else -> throw UnplayableListException("the segments are not audio")
        }
    }

    private companion object {
        const val AHEAD = 4
        const val RETRIES = 2
        const val MAX_LIST_BYTES = 1L shl 20
        const val MAX_PART_BYTES = 64L shl 20
    }
}

internal class HlsKey(val url: HttpUrl, val iv: ByteArray)
internal class HlsPart(val url: HttpUrl, val range: LongRange?, val key: HlsKey?)

/** [inner] 不为空时这份只是目录，真正的分片在里面那份 */
internal class HlsPlaylist(val parts: List<HlsPart>, val inner: HttpUrl?) {
    companion object {
        private const val MAX_PARTS = 20_000
        private val attribute = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

        fun parse(text: String, resolve: (String) -> HttpUrl?): HlsPlaylist {
            val lines = text.lines().map(String::trim).filter(String::isNotEmpty)
            if (lines.firstOrNull()?.removePrefix("\uFEFF") != "#EXTM3U") throw UnplayableListException("not a playlist")
            return Reader(lines) { resolve(it) ?: throw UnplayableListException("a segment has no usable address") }.run {
                if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) HlsPlaylist(emptyList(), best()) else HlsPlaylist(parts(), null)
            }
        }

        private fun attributes(line: String): Map<String, String> =
            attribute.findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].removeSurrounding("\"") }

        /** `长度@起点`，不写起点就接着同一个文件上一段的末尾 */
        private fun range(text: String, after: Long): LongRange {
            val length = text.substringBefore('@').toLongOrNull()?.takeIf { it > 0 } ?: throw UnplayableListException("a segment has a bad range")
            val start = if ('@' in text) text.substringAfter('@').toLongOrNull() ?: 0 else after
            return start until start + length
        }
    }

    private class Reader(private val lines: List<String>, private val resolve: (String) -> HttpUrl) {
        /** 单独列出的声音最合适；没有就要纯声音里码率最高的，都带画面时要最小的那份，声音是一样的 */
        fun best(): HttpUrl {
            val sounds = lines.filter { it.startsWith("#EXT-X-MEDIA:") }.map(::attributes).filter { it["TYPE"] == "AUDIO" && "URI" in it }
            (sounds.firstOrNull { it["DEFAULT"] == "YES" } ?: sounds.firstOrNull())?.let { return resolve(it.getValue("URI")) }
            val variants = lines.mapIndexedNotNull { index, line ->
                if (!line.startsWith("#EXT-X-STREAM-INF:")) return@mapIndexedNotNull null
                val link = lines.drop(index + 1).firstOrNull { !it.startsWith('#') } ?: return@mapIndexedNotNull null
                attributes(line) to link
            }
            fun rate(variant: Pair<Map<String, String>, String>) = variant.first["BANDWIDTH"]?.toLongOrNull() ?: 0
            val plain = variants.filter { "RESOLUTION" !in it.first }
            val chosen = plain.maxByOrNull(::rate) ?: variants.minByOrNull(::rate) ?: throw UnplayableListException("the playlist is empty")
            return resolve(chosen.second)
        }

        fun parts(): List<HlsPart> {
            // 没有结尾的是直播，还在往后长，接不出一首完整的歌
            if (lines.none { it.startsWith("#EXT-X-ENDLIST") }) throw UnplayableListException("live playlists cannot be played")
            var sequence = 0L
            var key: Map<String, String>? = null
            var pending: String? = null
            var end = 0L
            val found = ArrayList<HlsPart>()
            fun keyNow(): HlsKey? = key?.let { HlsKey(resolve(it["URI"].orEmpty()), iv(it["IV"], sequence)) }
            for (line in lines) when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-KEY:") -> key = attributes(line).takeIf { it["METHOD"] != "NONE" }?.also {
                    if (it["METHOD"] != "AES-128" || it["KEYFORMAT"] !in setOf(null, "identity")) throw UnplayableListException("the playlist is encrypted")
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> pending = line.substringAfter(':').trim()
                line.startsWith("#EXT-X-MAP:") -> attributes(line).let { map ->
                    found += HlsPart(resolve(map["URI"].orEmpty()), map["BYTERANGE"]?.let { range(it, 0) }, keyNow())
                }
                !line.startsWith('#') -> {
                    val range = pending?.let { range(it, end) }
                    end = range?.let { it.last + 1 } ?: 0
                    found += HlsPart(resolve(line), range, keyNow())
                    pending = null
                    sequence++
                    if (found.size > MAX_PARTS) throw UnplayableListException("the playlist is too long")
                }
            }
            return found
        }

        /** 没写就用分片的序号 */
        private fun iv(text: String?, sequence: Long): ByteArray {
            if (text == null) return ByteArray(16) { if (it < 8) 0 else (sequence shr (15 - it) * 8).toByte() }
            val digits = text.lowercase().removePrefix("0x").padStart(32, '0')
            return try {
                digits.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            } catch (_: NumberFormatException) {
                throw UnplayableListException("the playlist has a bad key")
            }
        }
    }
}

/** 从 TS 里取出声音。节目表通常每个分片开头都有，声音数据跨包，状态要一直留着 */
internal class TransportAudio {
    private var tablePid = -1
    private var audioPid = -1

    fun accepts(bytes: ByteArray): Boolean = bytes.size >= PACKET && bytes[0] == SYNC && (bytes.size < PACKET * 2 || bytes[PACKET] == SYNC)

    fun extract(bytes: ByteArray): ByteArray {
        val out = Buffer()
        for (at in 0..bytes.size - PACKET step PACKET) {
            if (bytes[at] != SYNC) throw UnplayableListException("a segment is damaged")
            val starts = bytes.byte(at + 1) and 0x40 != 0
            val pid = bytes.byte(at + 1) and 0x1f shl 8 or bytes.byte(at + 2)
            val fields = bytes.byte(at + 3)
            if (fields and 0x10 == 0) continue
            val from = at + 4 + if (fields and 0x20 != 0) 1 + bytes.byte(at + 4) else 0
            val until = at + PACKET
            if (from >= until) continue
            when {
                pid == 0 && starts -> readPrograms(bytes, from, until)
                pid == tablePid && starts -> readStreams(bytes, from, until)
                pid == audioPid -> (if (starts) from + 9 + bytes.byte(from + 8) else from).let { if (it < until) out.write(bytes, it, until - it) }
            }
        }
        if (audioPid < 0) throw UnplayableListException("the segments have no AAC or MP3 sound")
        return out.readByteArray()
    }

    private fun ByteArray.byte(at: Int): Int = getOrElse(at) { 0 }.toInt() and 0xff
    private fun ByteArray.short(at: Int): Int = byte(at) shl 8 or byte(at + 1)

    private fun readPrograms(bytes: ByteArray, from: Int, until: Int) {
        val table = from + 1 + bytes.byte(from)
        val end = minOf(until, table + 3 + (bytes.short(table + 1) and 0xfff) - 4)
        for (at in table + 8..end - 4 step 4) if (bytes.short(at) != 0) {
            tablePid = bytes.short(at + 2) and 0x1fff
            return
        }
    }

    private fun readStreams(bytes: ByteArray, from: Int, until: Int) {
        val table = from + 1 + bytes.byte(from)
        val end = minOf(until, table + 3 + (bytes.short(table + 1) and 0xfff) - 4)
        var at = table + 12 + (bytes.short(table + 10) and 0xfff)
        while (at + 5 <= end) {
            if (bytes.byte(at) in SOUNDS) {
                audioPid = bytes.short(at + 1) and 0x1fff
                return
            }
            at += 5 + (bytes.short(at + 3) and 0xfff)
        }
    }

    private companion object {
        const val PACKET = 188
        const val SYNC: Byte = 0x47
        /** MP3 的两种编号，和 ADTS 装着的 AAC */
        val SOUNDS = setOf(0x03, 0x04, 0x0f)
    }
}
