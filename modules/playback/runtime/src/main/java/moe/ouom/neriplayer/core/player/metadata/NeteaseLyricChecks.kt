package moe.ouom.neriplayer.core.player.metadata

/**
 * 记住哪些歌词刚向网易云取过
 *
 * 播放一首歌时原文、翻译、音译会接连各读一次，每次读到缓存都再联网核对的话，同一份内容要重复下载好几遍
 */
internal class NeteaseLyricChecks(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val checkedAtMs = object : LinkedHashMap<Long, Long>() {
        override fun removeEldestEntry(eldest: Map.Entry<Long, Long>): Boolean = size > MAX_SONGS
    }

    @Synchronized
    fun isRecent(songId: Long): Boolean =
        checkedAtMs[songId]?.let { nowMs() - it < RECENT_MS } == true

    @Synchronized
    fun record(songId: Long) {
        checkedAtMs[songId] = nowMs()
    }

    @Synchronized
    fun clear() = checkedAtMs.clear()

    companion object {
        const val RECENT_MS = 10 * 60_000L
        private const val MAX_SONGS = 64
    }
}
