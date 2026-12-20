package moe.ouom.neriplayer.data.sync.archive.v5

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveCodec
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveObject
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveRecords
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveWorkspace
import moe.ouom.neriplayer.data.sync.archive.SyncLoadedArchive
import moe.ouom.neriplayer.data.sync.archive.SyncLoadedLegacy
import moe.ouom.neriplayer.data.sync.archive.SyncLoadedRemote
import moe.ouom.neriplayer.data.sync.archive.SyncPreparedArchive
import moe.ouom.neriplayer.data.sync.archive.SyncRecordLyrics
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveCapacityException
import moe.ouom.neriplayer.data.sync.archive.compact.SyncArchiveCompactRecords
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4InputStream
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Objects
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Ref
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Stream
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4TreeReader
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4TreeWriter

internal class SyncArchiveV5Bridge(private val directory: File, private val release: (Set<String>) -> Unit) {
    private val objects = SyncArchiveV4Objects(directory)
    private val retained = SyncRetainedRecords(File(directory, "v5-base.records"))
    private var remote: SyncArchiveV5Remote? = null

    suspend fun prepare(header: SyncData, legacy: SyncSharedLegacy?, maximumLyricBytes: Long, checkActive: () -> Unit,
        write: suspend (OutputStream, SyncRecordLyrics) -> Long): SyncPreparedArchive =
        SyncArchiveWorkspace.create(directory).use { workspace ->
            val writer = SyncArchiveV4TreeWriter(objects, checkActive)
            val reader = SyncLyricGroupReader(objects, workspace.directory, checkActive)
            SyncLyricPoolBuilder(remote?.pool ?: SyncLyricPoolIndex.EMPTY, workspace.directory, reader, writer::leaf, checkActive).use { pool ->
                val lyrics = SyncLyricPoolWriter(pool, maximumLyricBytes)
                val file = File(workspace.directory, "main.records")
                val output = RecordOutput(file.outputStream().buffered())
                val count = output.use { write(it, lyrics) }
                legacy?.copyBodies(lyrics, checkActive)
                val publication = Publication(writer, workspace.directory, checkActive)
                val manifest = SyncArchiveV5Manifest(SyncArchiveV5Format.PROTOCOL, SyncArchiveV5Format.SCHEMA, header,
                    publication.main(Records(file, count, output.bytes, output.hash())), publication.legacy(legacy),
                    pool.build(maximumLyricBytes).let { index ->
                        SyncArchiveV5Pool(writer.stream(index.groups.map { it.ref }), index.bodies, index.bytes)
                    })
                prepared(SyncArchiveV5Format.manifest(manifest), writer.objects.values.toList())
            }
        }

    private fun prepared(content: ByteArray, refs: List<SyncArchiveV4Ref>) =
        SyncPreparedArchive(content, refs.mapTo(LinkedHashSet()) { it.path }, { excluded ->
            refs.asSequence().filter { it.path !in excluded }.map { SyncArchiveObject(it.path, objects.readCompressed(it)) }
        }, release)

    private class Records(val file: File, val count: Long, val bytes: Long, val hash: String)

    private inner class Publication(private val writer: SyncArchiveV4TreeWriter, private val workspace: File, private val checkActive: () -> Unit) {
        fun main(next: Records): SyncArchiveV5Main {
            val previous = remote
            return previous?.let { unchanged(next, it) ?: patched(next, it) }
                ?: SyncArchiveV5Main(pack(next), SyncArchiveV5Format.EMPTY_STREAM, next.count, next.bytes, next.hash)
        }

        private fun unchanged(next: Records, remote: SyncArchiveV5Remote): SyncArchiveV5Main? {
            val main = remote.manifest.main
            if (next.hash == main.rawHash) return main.also { writer.reuse(remote.base + remote.patch) }
            if (next.hash != main.base.rawHash) return null
            writer.reuse(remote.base)
            return SyncArchiveV5Main(main.base, SyncArchiveV5Format.EMPTY_STREAM, next.count, next.bytes, next.hash)
        }

        private fun patched(next: Records, remote: SyncArchiveV5Remote): SyncArchiveV5Main? {
            val base = retained.find(remote.manifest.main.base, checkActive) ?: return null
            val file = difference(base, next.file, remote.patchLimit * MAX_PATCH_RATIO) ?: return null
            val patch = SyncArchiveV4TreeWriter(objects, checkActive)
            val stream = patch.write(listOf(file))
            if (patch.objects.values.sumOf { it.compressedBytes.toLong() } > remote.patchLimit) return null
            writer.reuse(remote.base + patch.objects.values)
            return SyncArchiveV5Main(remote.manifest.main.base, stream, next.count, next.bytes, next.hash)
        }

        /** 改动太大、补丁超过 [maximumBytes] 时返回空值 */
        private fun difference(base: File, next: File, maximumBytes: Long): File? {
            val patch = File(workspace, "main.patch")
            val fits = BufferedInputStream(base.inputStream()).use { source ->
                BufferedInputStream(next.inputStream()).use { target ->
                    BufferedOutputStream(patch.outputStream()).use { SyncRecordPatch.write(source, target, it, maximumBytes, checkActive) }
                }
            }
            return patch.takeIf { fits }
        }

        fun legacy(source: SyncSharedLegacy?): SyncArchiveV5Records {
            if (source == null) return SyncArchiveV5Format.EMPTY_RECORDS
            val previous = remote?.takeIf { it.manifest.legacy.rawHash == source.rawHash }
                ?: return pack(Records(source.frames, source.records, source.rawBytes, source.rawHash))
            writer.reuse(previous.legacy)
            return previous.manifest.legacy
        }

        private fun pack(records: Records): SyncArchiveV5Records {
            if (records.count == 0L) return SyncArchiveV5Format.EMPTY_RECORDS
            return records.file.inputStream().buffered().use { input ->
                SyncArchiveCompactRecords.packAlone(input, workspace, checkActive).use { packed ->
                    SyncArchiveV5Records(writer.write(packed.mainParts), records.count, records.bytes, records.hash)
                }
            }
        }
    }

    /** 只读取，不改变下一次发布的基线；调用方确认整份归档可用后再 [retain] */
    suspend fun load(content: ByteArray, maximumLyricBytes: Long, verifyRemote: Boolean,
        fetch: suspend (String) -> Result<ByteArray>,
        cachedRemoteVerifier: ((String, ByteArray) -> Boolean)?, checkActive: () -> Unit): SyncLoadedArchive {
        val manifest = SyncArchiveV5Format.readManifest(content)
        // 正文总量写在清单里，超出本机承受范围时不必先下载
        if (manifest.pool.bodyBytes > maximumLyricBytes) throw SyncArchiveCapacityException("Sync lyrics exceed safe capacity")
        val reusable = retained.find(manifest.main.base, checkActive)
        requireStorage(manifest, reusable)
        suspend fun part(stream: SyncArchiveV4Stream): Part =
            SyncArchiveV4TreeReader(objects, fetch, verifyRemote, cachedRemoteVerifier).let { Part(it.read(stream), it.refs) }
        val base = part(manifest.main.base.stream)
        val patch = part(manifest.main.patch)
        val legacy = part(manifest.legacy.stream)
        val pool = part(manifest.pool.stream)
        val workspace = SyncArchiveWorkspace.create(directory)
        try {
            val baseFile = reusable ?: unpack(manifest.main.base, base.leaves, workspace.directory, "main.records", checkActive)
            val legacyFile = unpack(manifest.legacy, legacy.leaves, workspace.directory, "legacy.records", checkActive)
            requireLegacyRecords(manifest.legacy, legacyFile, checkActive)
            val bodies = SyncLyricPoolBodies.load(pool.leaves, manifest.pool, File(workspace.directory, "lyrics"),
                SyncLyricGroupReader(objects, workspace.directory, checkActive))
            val source = SyncLoadedLegacy(manifest.legacy.rawHash, manifest.legacy.records, manifest.legacy.rawBytes, legacyFile)
            return SyncLoadedArchive(manifest.header, manifest.main.records, manifest.main.rawBytes,
                (base.refs + patch.refs + legacy.refs + pool.refs).mapTo(LinkedHashSet()) { it.path },
                { open(manifest.main, baseFile, patch.leaves, checkActive) }, source.takeIf { it.records > 0L }, workspace,
                SyncLyricPoolReader(bodies, maximumLyricBytes), bodies,
                SyncLoadedRemote(SyncArchiveV5Remote(manifest, base.refs, patch.refs, legacy.refs, bodies.index), baseFile))
        } catch (failure: Throwable) {
            try { workspace.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private class Part(val leaves: List<SyncArchiveV4Ref>, val refs: List<SyncArchiveV4Ref>)

    /** 整份归档读取成功后才作为下一次发布的基线 */
    fun retain(loaded: SyncLoadedRemote) {
        retained.adopt(loaded.base)
        remote = loaded.archive
    }

    fun forget() {
        remote = null
        retained.clear()
    }

    private fun open(main: SyncArchiveV5Main, base: File, patch: List<SyncArchiveV4Ref>, checkActive: () -> Unit): InputStream {
        val input = base.inputStream().buffered()
        if (main.patch.root == null) return input
        val records = SyncRecordPatch.apply(input, main.base.records, SyncArchiveV4InputStream(patch, objects).buffered(), checkActive)
        return SyncVerifiedRecords(records, main.rawBytes, main.rawHash)
    }

    private fun unpack(records: SyncArchiveV5Records, leaves: List<SyncArchiveV4Ref>, workspace: File, name: String, checkActive: () -> Unit): File {
        val file = File(workspace, name)
        val output = RecordOutput(BufferedOutputStream(file.outputStream()))
        output.use {
            if (leaves.isNotEmpty()) BufferedInputStream(SyncArchiveV4InputStream(leaves, objects)).use { input ->
                SyncArchiveCompactRecords.unpackAlone(input, output, records.rawBytes, workspace, checkActive)
            }
        }
        require(output.bytes == records.rawBytes && output.hash() == records.rawHash) { "Sync unpacked stream checksum mismatch" }
        return file
    }

    private fun requireLegacyRecords(legacy: SyncArchiveV5Records, file: File, checkActive: () -> Unit) {
        file.inputStream().buffered().use { input ->
            SyncArchiveRecords.visit(input, legacy.records, legacy.rawBytes, checkActive) { _, payload ->
                require(payload.size <= SyncArchiveV5Format.MAX_LEGACY_RECORD_BYTES) { "Single legacy lyric record exceeds safe budget" }
            }
        }
    }

    /** 还原后的大小写在清单里，放不下时在下载和解包之前就停止，不把设备存储写满；本机已有的基线不必再写一份 */
    private fun requireStorage(manifest: SyncArchiveV5Manifest, reusableBase: File?) {
        val base = if (reusableBase == null) manifest.main.base.rawBytes else 0L
        val restored = Math.addExact(Math.addExact(base, manifest.legacy.rawBytes), manifest.pool.bodyBytes)
        val available = directory.usableSpace
        if (available > 0L && restored > available) throw SyncArchiveCapacityException("Sync archive exceeds available storage")
    }

    private class RecordOutput(private val target: OutputStream) : OutputStream() {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val result by lazy { SyncArchiveCodec.hex(digest.digest()) }
        var bytes = 0L
            private set

        override fun write(value: Int) {
            digest.update(value.toByte())
            target.write(value)
            bytes++
        }

        override fun write(source: ByteArray, offset: Int, length: Int) {
            digest.update(source, offset, length)
            target.write(source, offset, length)
            bytes += length
        }

        fun hash(): String = result
        override fun flush() = target.flush()
        override fun close() = target.close()
    }

    private companion object {
        /** 记录压缩后通常只剩三分之一到五分之一，原始补丁超出这个倍数就不必再压缩比较 */
        const val MAX_PATCH_RATIO = 16L
    }
}
