@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.sync.archive.v5

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveCodec
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveLimits
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveRecords
import moe.ouom.neriplayer.data.sync.archive.SyncLoadedLegacy
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveCapacityException
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy

internal class SyncSharedLegacy(
    val records: Long, val rawBytes: Long, val rawHash: String, val frames: File, private val bodies: File?
) {
    /** 远端来源的正文已经在池里；本机新建的来源连同正文一起写入，正文按内容重新计算引用，损坏会表现为缺失 */
    fun copyBodies(target: SyncLyricPoolWriter, checkActive: () -> Unit) {
        bodies?.let { file ->
            DataInputStream(file.inputStream().buffered()).use { input ->
                while (true) {
                    checkActive()
                    val length = readLength(input) ?: break
                    val _ = target.add(ByteArray(length).also(input::readFully))
                }
            }
        }
        SyncVerifiedRecords(frames.inputStream().buffered(), rawBytes, rawHash).use { input ->
            SyncArchiveRecords.visit(input, records, rawBytes, checkActive) { _, payload ->
                target.retain(ProtoBuf.decodeFromByteArray<SyncSong>(payload))
            }
        }
    }

    private fun readLength(input: DataInputStream): Int? {
        val first = input.read()
        if (first < 0) return null
        val length = (first shl 24) or (input.readUnsignedByte() shl 16) or input.readUnsignedShort()
        require(length in 1..SyncArchiveLimits.MAX_RECORD_BYTES) { "Invalid retained lyric body" }
        return length
    }
}

/**
 * 旧歌词来源在归档里不可变，后续每次发布都要原样带上。
 *
 * 本地只留引用形式的记录和它们用到的正文，跨设备升级后也不必再展开成几十兆的全文副本。
 */
internal class SyncSharedLegacyStore(private val directory: File) {
    var current: SyncSharedLegacy? = null
        private set

    fun clear() {
        current = null
        File(directory, FRAMES).delete()
        File(directory, BODIES).delete()
    }

    fun capture(candidates: Sequence<SyncSong>, maximumLyricBytes: Long, checkActive: () -> Unit = {}) {
        publish { frames, bodies ->
            val lyrics = SyncLyricPoolWriter(CapturedBodies { writeBody(bodies, it) }, maximumLyricBytes)
            var count = 0L
            var bytes = 0L
            for (song in SyncSongLyricMergePolicy.distinctCandidates(candidates)) {
                checkActive()
                val payload = ProtoBuf.encodeToByteArray(lyrics.override(song))
                if (payload.size > SyncArchiveV5Format.MAX_LEGACY_RECORD_BYTES)
                    throw SyncArchiveCapacityException("Single legacy lyric record exceeds safe budget")
                bytes += payload.size + FRAME_BYTES
                if (bytes > SyncArchiveV5Format.MAX_LEGACY_BYTES)
                    throw SyncArchiveCapacityException("Legacy lyric source exceeds safe capacity")
                frames.writeByte(LEGACY_RECORD_KIND)
                frames.writeInt(payload.size)
                frames.write(payload)
                count++
            }
            count
        }
    }

    /** 远端的来源原样留用，只搬动已解包的记录 */
    fun adopt(source: SyncLoadedLegacy?) {
        clear()
        if (source == null) return
        val frames = File(directory, FRAMES)
        check(source.file.renameTo(frames)) { "Unable to retain legacy lyric source" }
        current = SyncSharedLegacy(source.records, source.rawBytes, source.receipt, frames, null)
    }

    private fun publish(write: (DataOutputStream, DataOutputStream) -> Long) {
        current = null
        val frames = File(directory, FRAMES)
        val bodies = File(directory, BODIES)
        val digest = MessageDigest.getInstance("SHA-256")
        val records = replace(frames, { DigestOutputStream(it, digest) }) { frameOutput ->
            replace(bodies, { it }) { bodyOutput -> write(frameOutput, bodyOutput) }
        }
        if (records == 0L) clear()
        else current = SyncSharedLegacy(records, frames.length(), SyncArchiveCodec.hex(digest.digest()), frames, bodies)
    }

    private fun replace(target: File, wrap: (OutputStream) -> OutputStream, write: (DataOutputStream) -> Long): Long {
        val temporary = File.createTempFile("legacy-v5-", ".tmp", directory)
        try {
            val records = FileOutputStream(temporary).use { file ->
                val output = DataOutputStream(wrap(file).buffered())
                write(output).also { output.flush() }
            }
            check(temporary.renameTo(target)) { "Unable to retain legacy lyric source" }
            return records
        } finally {
            temporary.delete()
        }
    }

    private fun writeBody(output: DataOutputStream, body: ByteArray) {
        output.writeInt(body.size)
        output.write(body)
    }

    private class CapturedBodies(private val write: (ByteArray) -> Unit) : SyncLyricBodies {
        private val sizes = HashMap<SyncLyricKey, Int>()
        override var liveBytes = 0L
            private set
        override val liveBodies: Long get() = sizes.size.toLong()

        override fun use(key: SyncLyricKey, body: ByteArray) {
            if (sizes.put(key, body.size) != null) return
            write(body)
            liveBytes += body.size
        }

        override fun use(key: SyncLyricKey): Int = sizes.getValue(key)
    }

    private companion object {
        const val FRAMES = "legacy-v5.records"
        const val BODIES = "legacy-v5.bodies"
        const val LEGACY_RECORD_KIND = 15
        const val FRAME_BYTES = 5L
    }
}
