@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.sync.archive

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncSong
import org.junit.rules.TemporaryFolder

/** 早期版本按整条记录去重，来源里会留下只差展示字段的重复候选 */
internal class V4SourceFixture(private val temporary: TemporaryFolder, songs: List<SyncSong>) {
    private val directory = temporary.newFolder()
    private val cache = SyncArchiveCache(directory)
    private val content: ByteArray
    private val objects = HashMap<String, ByteArray>()
    val payloadBytes: Long

    init {
        val chunks = ArrayList<SyncArchiveRef>()
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { output ->
            for (song in songs) {
                val payload = ProtoBuf.encodeToByteArray(song)
                output.writeByte(15)
                output.writeInt(payload.size)
                output.write(payload)
            }
        }
        chunks += cache.store(raw.toByteArray(), index = false)
        val root = chunks.single()
        objects[root.path] = cache.readCompressed(root)
        payloadBytes = raw.size() - songs.size * 5L
        val source = SyncLegacyLyricSource(root, songs.size.toLong(), raw.size().toLong(), 1)
        content = SyncArchiveCodec.manifest(SyncArchiveManifest(3, SyncData(lastModified = 1), null, 0, 0, 0, source))
    }

    suspend fun adopt(reader: SyncArchiveRepository) {
        reader.read(content) { Result.success(objects.getValue(it)) }.getOrThrow()
    }
}
