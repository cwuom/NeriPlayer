package moe.ouom.neriplayer.core.player.metadata

import android.app.Application
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.resolveStoredLyricText
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource

/**
 * 只读本机已有的原文歌词：用户编辑或匹配过的、音频文件内嵌或随下载保存的、以前缓存过的网易云歌词。
 *
 * 与播放页的读取不同，这里既不联网，也不触发后台刷新；哪里都没有时返回空列表。
 */
internal suspend fun readStoredLyrics(
    song: SongItem,
    application: Application,
    neteaseCache: LruCache<Long, NeteaseLyricsCacheEntry>
): List<LyricEntry> = withContext(Dispatchers.IO) {
    val texts = sequenceOf(
        { resolveStoredLyricText(song.matchedLyric, song.originalLyric) },
        { embeddedLyric(song, application) },
        { PlayerDependencies.downloads.getLyricContent(application, song) }
    )
    texts.mapNotNull { it() }.firstOrNull { it.isNotBlank() }
        ?.let { PlayerLyricsProvider.parseLocalLyricOverride(it, song.durationMs, "已存歌词解析失败") }
        ?: NeteaseTrackInsightSource.subjectOf(song)
            ?.let { neteaseCache.get(it) ?: PlayerLyricsProvider.readPersistedNeteaseLyricsEntry(it) }
            ?.preferredLyricEntries
            .orEmpty()
}

private fun embeddedLyric(song: SongItem, application: Application): String? =
    if (!song.isLocalSong()) null
    else LocalMediaSupport.inspectLyricsFast(application, song, includeEmbeddedFallback = true).lyric
