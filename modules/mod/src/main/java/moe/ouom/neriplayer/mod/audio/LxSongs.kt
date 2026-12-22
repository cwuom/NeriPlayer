package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.data.model.SongItem

/** 一首歌在洛雪各个平台上的编号。对应关系找到以后会记住，换脚本、换音质都不用重新搜 */
internal class LxSongs(private val platforms: LxPlatforms, private val now: () -> Long) {
    private class Match(val id: LxSongId?, val foundAt: Long)

    private val matches = Collections.synchronizedMap(object : LinkedHashMap<String, Match>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Match>) = size > MAX_MATCHES
    })

    /** 几个音质会同时来问同一首歌，每个平台一次只搜一回 */
    private val searching = LxPlatform.entries.associateWith { Mutex() }

    /** 歌曲本来所在的平台，编号可以直接用；其他来源的歌返回 null */
    fun home(song: SongItem): LxPlatform? = when (ModSongs.sourceOf(song)) {
        ModSongs.SOURCE_NETEASE -> LxPlatform.NetEase
        else -> LxSongRef.from(song)?.platform
    }

    suspend fun idOn(platform: LxPlatform, song: SongItem): LxSongId? {
        if (platform != home(song)) return matched(platform, song)
        return LxSongRef.from(song)?.id ?: LxMusicInfo.netease(song)
    }

    private suspend fun matched(platform: LxPlatform, song: SongItem): LxSongId? = searching.getValue(platform).withLock {
        val key = "${platform.id}|${song.id}|${song.name}"
        // 没搜到也记一会儿，否则每次播放同一首歌都要重新搜；但可能只是当时网络不好，过后再试
        val known = matches[key]?.takeIf { it.id != null || now() - it.foundAt < MISS_MILLIS }
        if (known != null) return known.id
        try {
            platforms.find(platform, song).also { matches[key] = Match(it, now()) }
        } catch (_: IOException) {
            null
        }
    }

    private companion object {
        const val MAX_MATCHES = 200
        const val MISS_MILLIS = 10L * 60 * 1000
    }
}
