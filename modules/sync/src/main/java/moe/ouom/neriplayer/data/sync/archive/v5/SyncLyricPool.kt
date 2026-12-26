package moe.ouom.neriplayer.data.sync.archive.v5

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.data.sync.archive.compact.SyncLyricBodyCodec
import moe.ouom.neriplayer.data.sync.archive.compact.SyncLyricBodyWire
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Objects
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Ref

/** 正文池里的一组歌词，恰好是一个归档对象 */
internal class SyncLyricGroup(val ref: SyncArchiveV4Ref, val keys: List<SyncLyricKey>, val sizes: List<Int>) {
    val bytes: Long = sizes.sumOf { it.toLong() }
}

/** 远端正文池的目录：哪些正文在哪一组。发布时据此直接引用旧组，不再编码和上传 */
internal class SyncLyricPoolIndex(val groups: List<SyncLyricGroup>) {
    class Location(val offset: Long, val size: Int)

    private val locations = HashMap<SyncLyricKey, Location>()
    val bytes: Long
    val bodies: Long get() = locations.size.toLong()

    init {
        var offset = 0L
        for (group in groups) group.keys.forEachIndexed { index, key ->
            val size = group.sizes[index]
            require(locations.put(key, Location(offset, size)) == null) { "Duplicate shared lyric body" }
            offset += size
        }
        bytes = offset
    }

    fun find(key: SyncLyricKey): Location? = locations[key]

    companion object { val EMPTY = SyncLyricPoolIndex(emptyList()) }
}

/** 已解码的正文放在工作区文件里，只有被引用的歌词才会变成字符串 */
internal class SyncLyricPoolBodies private constructor(val index: SyncLyricPoolIndex, private val file: RandomAccessFile) : Closeable {
    fun read(key: SyncLyricKey): ByteArray {
        val location = locate(key)
        file.seek(location.offset)
        return ByteArray(location.size).also(file::readFully)
    }

    fun size(key: SyncLyricKey): Int = locate(key).size

    private fun locate(key: SyncLyricKey) = requireNotNull(index.find(key)) { "Missing shared lyric body" }

    override fun close() = file.close()

    companion object {
        private val parallel = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

        suspend fun load(leaves: List<SyncArchiveV4Ref>, pool: SyncArchiveV5Pool, target: File,
            reader: SyncLyricGroupReader): SyncLyricPoolBodies {
            val groups = ArrayList<SyncLyricGroup>(leaves.size)
            var remaining = pool.bodyBytes
            BufferedOutputStream(target.outputStream()).use { output ->
                for (batch in leaves.chunked(parallel)) {
                    val decoded = coroutineScope { batch.map { async(Dispatchers.Default) { reader.identified(it) } }.awaitAll() }
                    decoded.forEach { (group, bodies) ->
                        remaining -= group.bytes
                        require(remaining >= 0L) { "Sync lyric pool size mismatch" }
                        groups += group
                        bodies.forEach(output::write)
                    }
                }
            }
            val index = SyncLyricPoolIndex(groups)
            require(index.bodies == pool.bodies && index.bytes == pool.bodyBytes) { "Sync lyric pool size mismatch" }
            return SyncLyricPoolBodies(index, RandomAccessFile(target, "r"))
        }
    }
}

internal class SyncLyricGroupReader(private val objects: SyncArchiveV4Objects, private val workspace: File, private val checkActive: () -> Unit) {
    fun read(ref: SyncArchiveV4Ref): List<ByteArray> = SyncLyricBodyCodec.decode(objects.readRaw(ref).inputStream(), workspace, checkActive)

    fun identified(ref: SyncArchiveV4Ref): Pair<SyncLyricGroup, List<ByteArray>> {
        val bodies = read(ref)
        require(bodies.isNotEmpty()) { "Empty sync lyric group" }
        // 替换损坏字节会让内容与引用的哈希不符，再次发布时歌词就变了
        for (body in bodies) requireNotNull(SyncLyricBodyWire.strictText(body)) { "Sync lyric body is not valid text" }
        return SyncLyricGroup(ref, bodies.map(SyncLyricKey::of), bodies.map(ByteArray::size)) to bodies
    }
}

/**
 * 相对远端的正文池：旧组原样引用，只有新歌词会编码和上传。
 *
 * 不再引用的正文先留在旧组里，过半时才重排那一组；小组按大小翻倍合并，
 * 每段正文一生只会被重写很少几次，组数也不会随同步次数增长。
 */
internal class SyncLyricPoolBuilder(private val remote: SyncLyricPoolIndex, private val workspace: File,
    private val reader: SyncLyricGroupReader, private val store: (ByteArray) -> SyncArchiveV4Ref, private val checkActive: () -> Unit) : SyncLyricBodies, Closeable {
    private val stagedFile = File(workspace, "lyrics.staged")
    private val staged = BufferedOutputStream(stagedFile.outputStream())
    private val fresh = LinkedHashMap<SyncLyricKey, Int>()
    private val used = HashSet<SyncLyricKey>()
    override var liveBytes = 0L
        private set
    override val liveBodies: Long get() = used.size.toLong()

    override fun use(key: SyncLyricKey, body: ByteArray) {
        if (remote.find(key) == null && key !in fresh) {
            checkActive()
            fresh[key] = body.size
            staged.write(body)
        }
        val _ = use(key)
    }

    override fun use(key: SyncLyricKey): Int {
        val size = requireNotNull(remote.find(key)?.size ?: fresh[key]) { "Retained legacy lyric body is missing" }
        if (used.add(key)) liveBytes += size
        return size
    }

    fun build(maximumBytes: Long, maximumBodies: Long = SyncArchiveV5Format.MAX_BODIES): SyncLyricPoolIndex {
        staged.close()
        val plan = plan(maximumBytes, maximumBodies)
        val groups = ArrayList(plan.kept)
        val writer = GroupWriter(groups)
        for (group in plan.repacked) reader.read(group.ref).forEachIndexed { index, body ->
            if (group.keys[index] in used) writer.add(group.keys[index], body)
        }
        DataInputStream(stagedFile.inputStream().buffered()).use { input ->
            for ((key, size) in fresh) writer.add(key, ByteArray(size).also(input::readFully))
        }
        writer.flush()
        return SyncLyricPoolIndex(groups)
    }

    private class Plan(val kept: List<SyncLyricGroup>, val repacked: List<SyncLyricGroup>)

    private fun plan(maximumBytes: Long, maximumBodies: Long): Plan {
        val live = remote.groups.associateWith { group -> group.keys.indices.sumOf { if (group.keys[it] in used) group.sizes[it].toLong() else 0L } }
        val (kept, sparse) = remote.groups.partition { live.getValue(it) * 2 >= it.bytes }
        val keep = LinkedHashSet(kept)
        val repack = ArrayList(sparse)
        fun repack(group: SyncLyricGroup) { keep -= group; repack += group }
        // 无用正文也占对方的读取容量，字节或段数放不下时从浪费最多的组开始整理
        val unused = kept.associateWith { group -> group.keys.count { it !in used } }
        var bytes = liveBytes + kept.sumOf { it.bytes - live.getValue(it) }
        var bodies = liveBodies + unused.values.sum()
        for (group in kept.sortedByDescending { it.bytes - live.getValue(it) }) {
            if (bytes <= maximumBytes && bodies <= maximumBodies) break
            bytes -= group.bytes - live.getValue(group)
            bodies -= unused.getValue(group)
            repack(group)
        }
        var tail = (repack.sumOf(live::getValue) + fresh.values.sumOf { it.toLong() }) % GROUP_BYTES
        for (group in keep.sortedBy { it.bytes }) {
            if (group.bytes > 2 * tail || tail + group.bytes > GROUP_BYTES) break
            tail += live.getValue(group)
            repack(group)
        }
        return Plan(keep.toList(), repack)
    }

    private inner class GroupWriter(private val groups: MutableList<SyncLyricGroup>) {
        private val keys = ArrayList<SyncLyricKey>()
        private val bodies = ArrayList<ByteArray>()
        private var bytes = 0

        fun add(key: SyncLyricKey, body: ByteArray) {
            if (bytes + body.size > GROUP_BYTES || bodies.size == GROUP_BODIES) flush()
            keys += key
            bodies += body
            bytes += body.size
        }

        fun flush() {
            if (bodies.isEmpty()) return
            checkActive()
            val content = ByteArrayOutputStream()
            for (part in SyncLyricBodyCodec.encode(bodies, workspace, checkActive)) {
                part.inputStream().use { it.copyTo(content) }
                part.delete()
            }
            groups += SyncLyricGroup(store(content.toByteArray()), keys.toList(), bodies.map(ByteArray::size))
            keys.clear()
            bodies.clear()
            bytes = 0
        }
    }

    override fun close() = staged.close()

    companion object {
        /** 编码后最坏是正文的两倍多，仍放得进一个 4 MiB 的归档对象 */
        const val GROUP_BYTES = 1024 * 1024
        const val MAX_BODY_BYTES = GROUP_BYTES
        private const val GROUP_BODIES = 4096
    }
}
