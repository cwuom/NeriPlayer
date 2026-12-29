package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanQueueCapacity
import moe.ouom.neriplayer.lanltw.core.LanRoomPolicy

/** 旧版主控一次只收一首，一首一条地排队发。交得太多，之后的切歌、点歌都要等它们发完，这么多大约三秒 */
private const val OLDER_HOST_SONGS = 100

/**
 * 一次交给房间的很多首歌
 *
 * 房间不收的先挑出去，有一首不合规矩主控就会整批拒绝。放不下的也不交
 */
internal class LanQueueBatch(requested: List<SongItem>, private val queue: LanQueueState) {
    private val queued = queue.entries.mapTo(HashSet()) { it.track.stableKey }
    // 正在播放的那首留在原处，不会交出去，主控那边还是它原来的信息，所以也不拿来算地方
    private val playing = queue.entries.firstOrNull { it.id == queue.currentId }?.track?.stableKey
    private val offered: List<Pair<SongItem, ListenTogetherTrack>>

    init {
        val shareable = requested.mapNotNull { song -> sharedTrack(song)?.let { song to it } }
        val most = if (queue.acceptsBatch) LanRoomPolicy.MAX_QUEUE_SONGS else OLDER_HOST_SONGS
        val fitting = LanQueueCapacity.fitting(queue, sent(shareable)).take(most).mapTo(HashSet()) { it.stableKey }
        offered = shareable.filter { (_, track) -> track.stableKey == playing || track.stableKey in fitting }
    }

    /** 房间收下的歌，正在播放的那首也算 */
    val songs: List<SongItem> get() = offered.map { it.first }

    fun edits(placement: String): List<LanQueueEdit> {
        val tracks = sent(offered)
        if (tracks.isEmpty()) return emptyList()
        if (queue.acceptsBatch) return listOf(insert(tracks, placement))
        if (placement == "end" || playing == null) return tracks.map { insert(listOf(it), "end") }
        // 旧版主控一次收一首，每首都插在正在播放的歌后面，倒着交出去才能保持原来的先后
        return tracks.asReversed().map { insert(listOf(it), placement) }
    }

    private fun sent(songs: List<Pair<SongItem, ListenTogetherTrack>>): List<ListenTogetherTrack> =
        songs.map { it.second }.distinctBy { it.stableKey }.filterNot { it.stableKey == playing }

    private fun insert(tracks: List<ListenTogetherTrack>, placement: String) =
        LanQueueEdit("INSERT", queue.revision, tracks = tracks, placement = placement)

    private fun sharedTrack(song: SongItem): ListenTogetherTrack? = LanPlaybackBinding.track(song)?.takeIf {
        LanRoomPolicy.validIdentity(it) && LanRoomPolicy.validMetadata(it) && availableToRoom(it)
    }

    /** 成员手机里的歌别人拿不到，主控会拒绝；队列里已经有的可以挪动 */
    private fun availableToRoom(track: ListenTogetherTrack): Boolean =
        LanPlaybackBinding.isHost() || track.channelId !in setOf("local", "subsonic") || track.stableKey in queued
}
