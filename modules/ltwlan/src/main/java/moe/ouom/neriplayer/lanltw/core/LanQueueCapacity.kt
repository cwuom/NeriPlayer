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

    /** [tracks] 里没有重复的歌。队列里已经有的只是挪动，不占新的位置。挑够 [most] 首就停，每首都要算大小，歌多时很慢 */
    fun fitting(queue: LanQueueState, tracks: List<ListenTogetherTrack>, most: Int = LanRoomPolicy.MAX_QUEUE_SONGS): List<ListenTogetherTrack> =
        tracks.asSequence().filter(Room(queue)::take).take(most).toList()

    /** 房间还剩多少地方，每收下一首就少一些 */
    private class Room(queue: LanQueueState) {
        // 队列里原来就重复的歌以第一份为准，倒着放进去让它最后写入
        private val queued = queue.entries.asReversed().associate { it.track.stableKey to it.track }
        private var places = LanRoomPolicy.MAX_QUEUE_SONGS - queue.entries.size
        private var editBytes = LanQueueTransfer.MAX_BYTES - HEADER_BYTES
        private var queueBytes = editBytes - LanCodec.size(LanMessage("LAN_QUEUE_STATE", queueState = queue))

        /** 放得下就占好地方。已经满了的房间里，不多占地方的歌仍然能挪 */
        fun take(track: ListenTogetherTrack): Boolean {
            val old = queued[track.stableKey]
            val size = entrySize(track)
            val growth = size - (old?.let(::entrySize) ?: 0)
            val place = if (old == null) 1 else 0
            if (size > editBytes || growth > queueBytes.coerceAtLeast(0) || place > places.coerceAtLeast(0)) return false
            editBytes -= size
            queueBytes -= growth
            places -= place
            return true
        }
    }

    private fun entrySize(track: ListenTogetherTrack): Int =
        LanCodec.size(LanMessage("", track = track)) + ENTRY_BYTES
}
