package moe.ouom.neriplayer.data.sync.archive.budget

import java.io.IOException
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveLimits

/** 数据本身有效，只是超出当前协议或本机的容量；调用方可以据此改用容量更大的协议 */
class SyncArchiveCapacityException(message: String) : IOException(message)

/** 旧版应用和桌面端读取 V4 时的总量上限，主记录与旧歌词来源合并计算 */
internal fun requireV4SharedCapacity(records: Long, rawBytes: Long, objects: Long) {
    if (rawBytes > SyncArchiveLimits.MAX_V4_SHARED_RAW_BYTES || maxOf(records, objects) > SyncArchiveLimits.MAX_V4_SHARED_RECORDS)
        throw SyncArchiveCapacityException("Sync archive exceeds the shared V4 capacity")
}
