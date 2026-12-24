package moe.ouom.neriplayer.data.stats.insight

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.sync.mapping.toSongItem
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource

/**
 * 各首歌现在对应着哪首网易云曲目。
 *
 * 歌词匹配和情绪各自合并，同步来的可能是新匹配配着旧匹配的情绪；这台设备还没问过这首歌时，
 * 只有歌曲自己带着的匹配能认出来。同一首歌可能在几个歌单里，都算。
 */
class TrackMatches private constructor(songs: Sequence<SongItem>) {
    // 多数时候没有新的平台情绪，用到时才翻找歌曲
    private val subjects: Map<String, Set<String>> by lazy {
        val found = HashMap<String, Set<String>>()
        for (song in songs) {
            val subject = NeteaseTrackInsightSource.subjectOf(song)?.toString() ?: continue
            found.merge(song.stableKey(), setOf(subject), Set<String>::plus)
        }
        found
    }

    /** 不知道现在的匹配时无从核对，照收；下次播放发现对不上会重新询问 */
    internal fun accept(identityKey: String, mood: SyncTrackMood): Boolean {
        if (mood.source != InsightSource.Netease.storageKey) return true
        val current = subjects[identityKey] ?: return true
        return mood.subject in current
    }

    companion object {
        /** 只有统计、没有歌曲可以核对 */
        val None = TrackMatches(emptySequence())

        fun of(playlists: List<LocalPlaylist>) = TrackMatches(playlists.asSequence().flatMap(LocalPlaylist::songs))

        fun of(data: SyncData): TrackMatches {
            val playlists = data.playlists.asSequence().filterNot { it.isDeleted }.flatMap { it.songs }
            val favorites = data.favoritePlaylists.asSequence().filterNot { it.isDeleted }.flatMap { it.songs }
            val recent = data.recentPlays.asSequence().map { it.song }
            return TrackMatches((playlists + favorites + recent).map { it.toSongItem() })
        }
    }
}
