package moe.ouom.neriplayer.data.model.lan

import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack

@Serializable
data class LanQueueEntry(val id: String, val track: ListenTogetherTrack)

@Serializable
data class LanQueueState(
    val revision: Long = 0,
    val entries: List<LanQueueEntry> = emptyList(),
    val currentId: String? = null,
    val repeatMode: Int = 0,
    val shuffleEnabled: Boolean = false,
    /** 主控一次能收下很多首要插入的歌。旧版主控没有这一项，只能一首一首地发 */
    val acceptsBatch: Boolean = false
)

@Serializable
data class LanQueueEdit(
    val type: String,
    val baseRevision: Long = 0,
    val targetId: String? = null,
    val anchorId: String? = null,
    val ids: List<String> = emptyList(),
    val tracks: List<ListenTogetherTrack> = emptyList(),
    val currentIndex: Int? = null,
    val placement: String? = null,
    val repeatMode: Int? = null,
    val shuffleEnabled: Boolean? = null,
    val requestId: String? = null
)

@Serializable
data class LanQueueEditResult(val requestId: String, val revision: Long, val code: String? = null)

@Serializable
data class LanQueueChunk(
    val transferId: String,
    val kind: String,
    val index: Int,
    val count: Int,
    val byteLength: Int,
    val data: String
)

@Serializable
data class LanQueueAck(val transferId: String, val index: Int)
