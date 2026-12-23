@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.sync.archive.v5

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveCodec
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveRecords
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveManifestWireGuard
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Format
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Stream

/** 一条自成一体的紧凑记录流 */
@Serializable
internal data class SyncArchiveV5Records(
    @ProtoNumber(1) val stream: SyncArchiveV4Stream,
    @ProtoNumber(2) val records: Long = 0L,
    @ProtoNumber(3) val rawBytes: Long = 0L,
    @ProtoNumber(4) val rawHash: String
)

/** 基线加补丁；补丁总是直接作用于基线，不会叠加成链 */
@Serializable
internal data class SyncArchiveV5Main(
    @ProtoNumber(1) val base: SyncArchiveV5Records,
    @ProtoNumber(2) val patch: SyncArchiveV4Stream,
    @ProtoNumber(3) val records: Long = 0L,
    @ProtoNumber(4) val rawBytes: Long = 0L,
    @ProtoNumber(5) val rawHash: String
)

@Serializable
internal data class SyncArchiveV5Pool(
    @ProtoNumber(1) val stream: SyncArchiveV4Stream,
    @ProtoNumber(2) val bodies: Long = 0L,
    @ProtoNumber(3) val bodyBytes: Long = 0L
)

@Serializable
internal data class SyncArchiveV5Manifest(
    @ProtoNumber(1) val protocol: Int,
    @ProtoNumber(2) val schema: Int,
    @ProtoNumber(3) val header: SyncData,
    @ProtoNumber(4) val main: SyncArchiveV5Main,
    @ProtoNumber(5) val legacy: SyncArchiveV5Records,
    @ProtoNumber(6) val pool: SyncArchiveV5Pool,
    @ProtoNumber(7) val publicationId: String? = null
)

/**
 * V5 按相对远端的改动发布：记录只写补丁，歌词正文只追加新的一组，其余对象原样引用。
 *
 * 归档对象、索引树和紧凑记录流沿用 V4 的格式，缓存与上传去重也继续按内容哈希复用。
 */
internal object SyncArchiveV5Format {
    const val PROTOCOL = 5
    const val SCHEMA = 1
    /** 主记录流不限总量：统计按页读写，常驻部分由读取端的元数据预算约束 */
    const val MAX_LEGACY_BYTES = 256L * 1024 * 1024
    /** 桌面端单条记录的上限，来源不可变，写入时就必须保证各端都能读取 */
    const val MAX_LEGACY_RECORD_BYTES = 32 * 1024 * 1024
    const val MAX_POOL_BYTES = 256L * 1024 * 1024
    const val MAX_BODIES = 524_288L
    private const val RECORD_FRAME_BYTES = 5L
    private const val OPERATION_BYTES = 10L
    private const val RECORD_STREAM_SLACK = 8L * SyncArchiveV4Format.MAX_RAW_BYTES
    val EMPTY_HASH = SyncArchiveCodec.digest(ByteArray(0))
    val EMPTY_STREAM = SyncArchiveV4Stream(null, 0L, 0L)
    val EMPTY_RECORDS = SyncArchiveV5Records(EMPTY_STREAM, rawHash = EMPTY_HASH)
    private val magic = "NPSYNC05".toByteArray(Charsets.US_ASCII)

    fun isManifest(bytes: ByteArray): Boolean = bytes.size >= magic.size &&
        magic.contentEquals(bytes.copyOfRange(0, magic.size))

    fun manifest(value: SyncArchiveV5Manifest): ByteArray {
        validate(value)
        return SyncArchiveV4Format.seal(magic, ProtoBuf.encodeToByteArray(value))
    }

    fun readManifest(bytes: ByteArray): SyncArchiveV5Manifest {
        require(isManifest(bytes)) { "Invalid sync v5 manifest" }
        val raw = SyncArchiveV4Format.open(bytes)
        SyncArchiveManifestWireGuard.validateV5(raw)
        return ProtoBuf.decodeFromByteArray<SyncArchiveV5Manifest>(raw).also(::validate)
    }

    private fun validate(value: SyncArchiveV5Manifest) {
        require(value.protocol == PROTOCOL && value.schema == SCHEMA) { "Unsupported sync archive version" }
        require(SyncArchiveRecords.header(value.header) == value.header) { "Sync manifest embeds unexpected records" }
        validateMain(value.main)
        validateRecords(value.legacy)
        require(value.legacy.rawBytes <= MAX_LEGACY_BYTES) { "Invalid sync v5 record bytes" }
        validatePool(value.pool)
    }

    private fun validateMain(value: SyncArchiveV5Main) {
        validateRecords(value.base)
        validateTotals(value.records, value.rawBytes, value.rawHash)
        SyncArchiveV4Format.validateStream(value.patch)
        if (value.patch.root == null) require(isBase(value)) { "Sync v5 records differ without a patch" }
        // 补丁只含操作和插入的记录，输出只能来自基线和补丁，两个方向都能在下载前算出上界
        val operations = Math.multiplyExact(Math.addExact(Math.addExact(value.base.records, value.records), 1L), OPERATION_BYTES)
        require(value.patch.rawBytes <= Math.addExact(operations, value.rawBytes)) { "Sync v5 patch exceeds its output" }
        require(value.rawBytes <= Math.addExact(value.base.rawBytes, value.patch.rawBytes)) { "Sync v5 records exceed their source" }
    }

    private fun isBase(value: SyncArchiveV5Main): Boolean =
        value.records == value.base.records && value.rawBytes == value.base.rawBytes && value.rawHash == value.base.rawHash

    private fun validateRecords(value: SyncArchiveV5Records) {
        SyncArchiveV4Format.validateStream(value.stream)
        validateTotals(value.records, value.rawBytes, value.rawHash)
        requireExpansion(value.stream.rawBytes, value.rawBytes, RECORD_STREAM_SLACK)
    }

    private fun validateTotals(records: Long, rawBytes: Long, rawHash: String) {
        SyncArchiveV4Format.validateHash(rawHash)
        require(rawBytes >= 0L) { "Invalid sync v5 record bytes" }
        require(records in 0L..rawBytes / RECORD_FRAME_BYTES) { "Invalid sync v5 record count" }
        if (records == 0L) requireNothing(rawBytes, rawHash)
    }

    /** 声明零条却带着内容的来源会被当成空来源丢弃，必须在这里拒绝 */
    private fun requireNothing(rawBytes: Long, rawHash: String) =
        require(rawBytes == 0L && rawHash == EMPTY_HASH) { "Invalid empty sync v5 records" }

    private fun validatePool(value: SyncArchiveV5Pool) {
        SyncArchiveV4Format.validateStream(value.stream)
        require(value.bodyBytes in 0L..MAX_POOL_BYTES) { "Invalid sync v5 lyric bytes" }
        require(value.bodies in value.stream.chunks..minOf(MAX_BODIES, value.bodyBytes)) { "Invalid sync v5 lyric count" }
        requireExpansion(value.stream.rawBytes, value.bodyBytes, SyncArchiveV4Format.MAX_RAW_BYTES.toLong())
    }

    /** 紧凑流最坏情况只比原始数据多出字典和帧头，声明更大的流说明清单不可信 */
    private fun requireExpansion(compact: Long, original: Long, slack: Long) {
        val maximum = Math.addExact(Math.multiplyExact(original, 8L), slack)
        require(compact <= maximum) { "Sync compact streams exceed decoded budget" }
    }
}
