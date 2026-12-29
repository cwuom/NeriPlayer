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
internal class LanQueueBatch(requested: List<SongItem>, private val queue: LanQueueState, private val placement: String) {
    private val queued = queue.entries.mapTo(HashSet()) { it.track.stableKey }
    // 正在播放的那首留在原处，不会交出去，主控那边还是它原来的信息，所以也不拿来算地方
    private val playing = queue.entries.firstOrNull { it.id == queue.currentId }?.track?.stableKey
    private val shareable = requested.mapNotNull { song -> sharedTrack(song)?.let { song to it } }
    private val fitting = LanQueueCapacity.fitting(
        queue, shareable.map { it.second }.distinctBy { it.stableKey }.filterNot { it.stableKey == playing }
    )
    private val oneByOne = if (queue.acceptsBatch) null else OneByOne(queue, fitting, atEnd = placement == "end" || playing == null)
    private val placed = (oneByOne?.placed ?: fitting).mapTo(HashSet()) { it.stableKey }

    /** 房间收下的歌，正在播放的那首也算。旧版主控一次收不完，只算这次交出去的和早就排在那里的 */
    val songs: List<SongItem> =
        shareable.filter { (_, track) -> track.stableKey == playing || track.stableKey in placed }.map { it.first }

    fun edits(): List<LanQueueEdit> = when {
        fitting.isEmpty() -> emptyList()
        oneByOne == null -> listOf(insert(fitting, placement))
        else -> oneByOne.tracks.map { insert(listOf(it), oneByOne.placement) }
    }

    private fun insert(tracks: List<ListenTogetherTrack>, placement: String) =
        LanQueueEdit("INSERT", queue.revision, tracks = tracks, placement = placement)

    private fun sharedTrack(song: SongItem): ListenTogetherTrack? = LanPlaybackBinding.track(song)?.takeIf {
        LanRoomPolicy.validIdentity(it) && LanRoomPolicy.validMetadata(it) && availableToRoom(it)
    }

    /** 成员手机里的歌别人拿不到，主控会拒绝；队列里已经有的可以挪动 */
    private fun availableToRoom(track: ListenTogetherTrack): Boolean =
        LanPlaybackBinding.isHost() || track.channelId !in setOf("local", "subsonic") || track.stableKey in queued
}

/**
 * 旧版主控这一次收哪几首、按什么先后交。[wanted] 是想加的歌，不含正在播放的那首
 *
 * 超过 [OLDER_HOST_SONGS] 首时同一批歌要加几次。已经排好的不再动，从它们后面接着加，几次加完和一次加完的先后一样
 */
private class OneByOne(queue: LanQueueState, wanted: List<ListenTogetherTrack>, atEnd: Boolean) {
    /** 正在播放的歌后面依次是 [wanted] 里的第几首，不在里面的是 -1 */
    private val waiting = run {
        val order = wanted.withIndex().associate { (index, track) -> track.stableKey to index }
        queue.entries.drop(queue.entries.indexOfFirst { it.id == queue.currentId } + 1).map { order[it.track.stableKey] ?: -1 }
    }

    /** 不用再动的有几首。下一首播放时每首都紧跟着正在播放的歌插进去，排好的不够一次的量就从头再交一遍 */
    private val settled = settledSongs(atEnd).takeIf { atEnd || it >= OLDER_HOST_SONGS } ?: 0
    private val appends = atEnd || settled > 0

    // 旧版主控插不到队列中间，排好的歌后面还有别的歌时只能停在这里，硬插会打乱先后
    private val turn = if (!atEnd && appends && -1 in waiting) emptyList() else wanted.drop(settled).take(OLDER_HOST_SONGS)

    val placement = if (appends) "end" else "next"

    /** 每首都插在正在播放的歌后面时，倒着交出去才能保持原来的先后 */
    val tracks = if (appends) turn else turn.asReversed()

    /** 交完以后已经在该在的位置上的歌 */
    val placed = wanted.take(settled) + turn

    /** [wanted] 开头有几首已经按先后排在该在的位置上。夹在中间的是更后面的歌，轮到时会挪走，不影响 */
    private fun settledSongs(atEnd: Boolean): Int {
        val row = if (atEnd) waiting.drop(waiting.lastIndexOf(0).coerceAtLeast(0)) else waiting.takeWhile { it >= 0 }
        if (-1 in row) return 0
        return row.fold(0) { count, index -> if (index == count) count + 1 else count }
    }
}
