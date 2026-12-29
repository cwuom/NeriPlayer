package moe.ouom.neriplayer.kmp.playback

/** 队列放到了哪里：第几首、第几毫秒，那一首是谁 */
internal data class PlaySpot(val index: Int, val positionMs: Long, val key: String) {
    override fun toString(): String = "$index $positionMs $key"
}

/** 认不出来时是 null */
internal fun PlaySpot(text: String): PlaySpot? {
    val parts = text.split(' ', limit = 3)
    if (parts.size < 3) return null
    return PlaySpot(parts[0].toIntOrNull() ?: return null, parts[1].toLongOrNull() ?: return null, parts[2])
}

/** 从 [spot] 接着放，连同第几毫秒。存下的队列旧一些时那首歌可能挪过位置；已经不在里面的话，从队列自己记着的那首开头放 */
internal fun PlayQueue.at(spot: PlaySpot): Pair<PlayQueue, Long> {
    val index = if (songs.getOrNull(spot.index)?.key == spot.key) spot.index else songs.indexOfFirst { it.key == spot.key }
    return if (index < 0) this to 0L else copy(index = index) to spot.positionMs
}
