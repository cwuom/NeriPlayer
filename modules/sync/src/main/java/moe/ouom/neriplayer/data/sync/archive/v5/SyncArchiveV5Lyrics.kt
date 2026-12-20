@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.sync.archive.v5

import java.security.MessageDigest
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.hasSyncLyricText
import moe.ouom.neriplayer.data.sync.archive.SyncRecordLyrics
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveCapacityException

/** 正文的内容哈希。四个长整数比十六进制文本省一半内存，十万段歌词的索引也只有几兆 */
internal data class SyncLyricKey(private val a: Long, private val b: Long, private val c: Long, private val d: Long) {
    fun reference(): String = buildString(SyncLyricReference.LENGTH) {
        append(SyncLyricReference.SHARED)
        for (part in longArrayOf(a, b, c, d)) append(java.lang.Long.toHexString(part).padStart(16, '0'))
    }

    companion object {
        fun of(body: ByteArray): SyncLyricKey {
            val hash = MessageDigest.getInstance("SHA-256").digest(body)
            return SyncLyricKey(part(hash, 0), part(hash, 1), part(hash, 2), part(hash, 3))
        }

        private fun part(hash: ByteArray, index: Int): Long {
            var value = 0L
            for (offset in index * Long.SIZE_BYTES until (index + 1) * Long.SIZE_BYTES) value = (value shl 8) or (hash[offset].toLong() and 0xFF)
            return value
        }
    }
}

/** 歌词字段的线上形式：空串原样保留，`#哈希` 指向正文池，`=全文` 只用于超过单组上限的歌词 */
internal object SyncLyricReference {
    const val SHARED = '#'
    private const val INLINE = '='
    const val LENGTH = 65
    private val pattern = Regex("#[0-9a-f]{64}")

    fun inline(text: String): String = INLINE + text
    fun isShared(value: String): Boolean = value.startsWith(SHARED)

    fun key(value: String): SyncLyricKey {
        require(pattern.matches(value)) { "Invalid sync lyric reference" }
        fun part(index: Int) = java.lang.Long.parseUnsignedLong(value.substring(1 + index * 16, 17 + index * 16), 16)
        return SyncLyricKey(part(0), part(1), part(2), part(3))
    }

    fun inlineText(value: String): String {
        require(value.startsWith(INLINE)) { "Invalid sync lyric reference" }
        return value.substring(1)
    }
}

/**
 * 引用展开后的总量。内存里的正文共享同一实例，写入本机存储时却仍是每首歌一份全文，
 * 一段正文被上万首歌引用就足以占满磁盘，所以按展开大小另设上限。
 */
private class SyncLyricExpansion(maximumBytes: Long) {
    private val limit = Math.multiplyExact(maximumBytes, REPEATS)
    private var bytes = 0L

    fun add(size: Int) {
        if (size > limit - bytes) throw SyncArchiveCapacityException("Sync lyrics expand beyond safe capacity")
        bytes += size
    }

    private companion object { const val REPEATS = 4L }
}

/** 歌词正文的去处，每段正文只保存一次 */
internal interface SyncLyricBodies {
    val liveBytes: Long
    val liveBodies: Long
    fun use(key: SyncLyricKey, body: ByteArray)

    /** 引用已经保存过的正文，返回它的大小 */
    fun use(key: SyncLyricKey): Int
}

/** 写入端：每段正文只进池一次，远端已有的正文直接引用，同一文本重复出现时复用已算出的引用 */
internal class SyncLyricPoolWriter(private val pool: SyncLyricBodies, private val maximumBytes: Long) : SyncRecordLyrics {
    private class Shared(val key: SyncLyricKey?, val reference: String, val bytes: Int)

    private val references = HashMap<String, Shared>()
    private val expansion = SyncLyricExpansion(maximumBytes)

    override fun override(song: SyncSong): SyncSong = SyncLyricTexts.map(song, ::reference)

    override fun container(song: SyncSong): SyncSong = song.also(::requireWithoutLyrics)

    private fun reference(text: String?): String? {
        if (text.isNullOrEmpty()) return text
        val shared = references.getOrPut(text) { share(text) }
        if (shared.key != null) expansion.add(shared.bytes)
        return shared.reference
    }

    private fun share(text: String): Shared {
        val body = text.toByteArray(Charsets.UTF_8)
        if (body.size > SyncLyricPoolBuilder.MAX_BODY_BYTES) return Shared(null, SyncLyricReference.inline(text), 0)
        val key = add(body)
        return Shared(key, key.reference(), body.size)
    }

    fun add(body: ByteArray): SyncLyricKey = SyncLyricKey.of(body).also { pool.use(it, body); requireCapacity() }

    /** 旧来源的记录原样沿用，只需要保证它指向的正文仍在池里 */
    fun retain(song: SyncSong) {
        for (key in sharedLyricKeys(song)) expansion.add(pool.use(key))
        requireCapacity()
    }

    private fun requireCapacity() {
        if (pool.liveBytes > maximumBytes || pool.liveBodies > SyncArchiveV5Format.MAX_BODIES)
            throw SyncArchiveCapacityException("Sync lyrics exceed safe capacity")
    }
}

internal fun requireWithoutLyrics(song: SyncSong) = require(!song.hasSyncLyricText()) { "Sync song container embeds lyrics" }

/** 一条记录中全部指向正文池的引用 */
internal fun sharedLyricKeys(song: SyncSong): List<SyncLyricKey> = listOfNotNull(
    song.matchedLyric, song.matchedTranslatedLyric, song.matchedRomanizedLyric,
    song.originalLyric, song.originalTranslatedLyric, song.originalRomanizedLyric
).filter(SyncLyricReference::isShared).map(SyncLyricReference::key)

/** 读取端：引用解析为共享的字符串实例，内存只随不重复的正文增长 */
internal class SyncLyricPoolReader(private val pool: SyncLyricPoolBodies, maximumBytes: Long) : SyncRecordLyrics {
    private class Text(val value: String, val bytes: Int)

    private val texts = HashMap<String, Text>()
    private val expansion = SyncLyricExpansion(maximumBytes)

    override fun override(song: SyncSong): SyncSong = SyncLyricTexts.map(song, ::text)

    override fun container(song: SyncSong): SyncSong = song.also(::requireWithoutLyrics)

    override fun measure(payload: ByteArray) {
        for (key in sharedLyricKeys(ProtoBuf.decodeFromByteArray<SyncSong>(payload))) expansion.add(pool.size(key))
    }

    private fun text(value: String?): String? {
        if (value.isNullOrEmpty()) return value
        if (!SyncLyricReference.isShared(value)) return SyncLyricReference.inlineText(value)
        val text = texts.getOrPut(value) {
            val body = pool.read(SyncLyricReference.key(value))
            Text(checkNotNull(SyncLyricTexts.share(String(body, Charsets.UTF_8))), body.size)
        }
        expansion.add(text.bytes)
        return text.value
    }
}
