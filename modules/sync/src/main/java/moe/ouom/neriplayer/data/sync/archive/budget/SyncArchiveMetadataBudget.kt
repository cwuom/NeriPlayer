@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.sync.archive.budget

import kotlinx.serialization.KSerializer
import kotlinx.serialization.protobuf.ProtoBuf

internal data class SyncArchiveMetadataLimits(
    val maxPayloadBytes: Long = 32L * 1024 * 1024,
    val maxObjects: Long = 131_072L
) {
    init {
        require(maxPayloadBytes > 0L && maxObjects > 0L) { "Invalid sync metadata limits" }
    }
}

internal class SyncArchiveMetadataBudget private constructor(
    private val limits: SyncArchiveMetadataLimits, private val written: Written
) {
    constructor(limits: SyncArchiveMetadataLimits) : this(limits, Written())

    private class Written(var objects: Long = 0L)

    private var payloadBytes = 0L
    private var objects = 0L

    /** 分页统计不常驻内存，单条有独立预算；整份归档的对象总数仍合并累计，重新核对的旧来源也包括在内 */
    val writtenObjects: Long get() = written.objects

    fun isolated(): SyncArchiveMetadataBudget = SyncArchiveMetadataBudget(limits, written)

    fun beginRecord(size: Int) {
        reserveBytes(size.toLong())
        addObject()
    }

    fun addObject() {
        if (objects == limits.maxObjects) throw SyncArchiveCapacityException("Sync retained objects exceed safe capacity")
        objects++
        written.objects++
    }

    fun inspect(kind: Int, payload: ByteArray, checkActive: () -> Unit) {
        SyncArchiveMetadataWire.inspect(kind, payload, this, checkActive)
    }

    fun <T> encode(serializer: KSerializer<T>, value: T, checkActive: () -> Unit): ByteArray {
        val preflight = SyncArchiveMetadataEncoder(limits.maxPayloadBytes - payloadBytes,
            limits.maxObjects - objects, checkActive)
        serializer.serialize(preflight, value)
        val bytes = ProtoBuf.encodeToByteArray(serializer, value)
        reserveBytes(bytes.size.toLong())
        objects += preflight.objects
        written.objects += preflight.objects
        return bytes
    }

    private fun reserveBytes(size: Long) {
        if (size > limits.maxPayloadBytes - payloadBytes) throw SyncArchiveCapacityException("Sync retained payload exceeds safe capacity")
        payloadBytes += size
    }
}
