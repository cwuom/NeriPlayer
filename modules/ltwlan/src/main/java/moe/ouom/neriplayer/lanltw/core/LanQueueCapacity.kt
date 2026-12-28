package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.protocol.LanCodec
import moe.ouom.neriplayer.lanltw.protocol.LanQueueTransfer

/** 房间的队列有首数和字节两个上限。超出时主控整批拒绝，所以交出去之前先挑出放得下的 */
object LanQueueCapacity {
    /** 每一项除了歌曲本身，还有编号和标点 */
    private const val ENTRY_BYTES = 40

    /** 消息里歌曲以外的字段 */
    private const val HEADER_BYTES = 1_024

    /** [tracks] 里没有重复的歌。队列里已经有的只是挪动，不占新的位置 */
    fun fitting(queue: LanQueueState, tracks: List<ListenTogetherTrack>): List<ListenTogetherTrack> {
        val queued = HashMap<String, ListenTogetherTrack>()
        queue.entries.forEach { if (it.track.stableKey !in queued) queued[it.track.stableKey] = it.track }
        var places = LanRoomPolicy.MAX_QUEUE_SONGS - queue.entries.size
        var editBytes = LanQueueTransfer.MAX_BYTES - HEADER_BYTES
        var queueBytes = editBytes - LanCodec.size(LanMessage("LAN_QUEUE_STATE", queueState = queue))
        return tracks.filter { track ->
            val old = queued[track.stableKey]
            val size = entrySize(track)
            val growth = if (old == null) size else size - entrySize(old)
            val fits = size <= editBytes && (growth <= 0 || growth <= queueBytes) && (old != null || places > 0)
            if (fits) {
                editBytes -= size
                queueBytes -= growth
                if (old == null) places--
            }
            fits
        }
    }

    private fun entrySize(track: ListenTogetherTrack): Int =
        LanCodec.size(LanMessage("", track = track)) + ENTRY_BYTES
}
