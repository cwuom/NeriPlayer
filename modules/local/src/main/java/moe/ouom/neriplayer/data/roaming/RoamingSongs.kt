package moe.ouom.neriplayer.data.roaming

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.TrackMood

/**
 * 同一首歌只留先出现的那份，只有曲风没有情绪的也算分析过。
 *
 * [played] 是播放统计里的歌，已经没有平台信息，要用统计自己的编号来认
 */
fun RoamingCatalog.Companion.of(
    songs: List<SongItem>, moods: Map<String, TrackMood>, played: List<Pair<String, SongItem>> = emptyList(),
    known: RoamingCatalog<SongItem>? = null
): RoamingCatalog<SongItem> = from(songs.asSequence().map { it.stableKey() to it } + played, moods, SongItem::roamingWords, { it.displayCoverUrl() }, known)

internal fun SongItem.roamingWords() = RoamingWords(
    titles = listOfNotNull(customName, name), artist = artist,
    lyric = matchedLyric?.takeIf(String::isNotBlank) ?: originalLyric
)
