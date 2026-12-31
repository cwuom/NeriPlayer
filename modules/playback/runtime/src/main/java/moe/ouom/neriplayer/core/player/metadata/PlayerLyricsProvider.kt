package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.extension.isExternalCatalogSong
import moe.ouom.neriplayer.data.model.server.isServerRadio

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.player.metadata/PlayerLyricsProvider
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.settings.playback.sanitized
import moe.ouom.neriplayer.lyrics.parser.convertPlainLyricsToEntries
import moe.ouom.neriplayer.lyrics.parser.normalizeLegacyLrcTimestamps
import android.app.Application
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.platform.lyrics.matching.editableLyricMatchSourcePriority
import moe.ouom.neriplayer.platform.lyrics.matching.extractPlainLyricsFromCollapsedTimedLyrics
import moe.ouom.neriplayer.lyrics.parser.hasEditableLyricWordTiming
import moe.ouom.neriplayer.platform.lyrics.matching.hasLrcTimestamp
import moe.ouom.neriplayer.platform.lyrics.matching.isExternalLyricDurationCompatible
import moe.ouom.neriplayer.platform.lyrics.matching.isReliableLyricMatchIdentity
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.lyrics.BiliSubtitleLyrics
import moe.ouom.neriplayer.platform.bilibili.lyrics.BiliSubtitleLyricsLoader
import moe.ouom.neriplayer.platform.bilibili.lyrics.BiliSubtitleTracks
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.BiliPartLookup
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliAvidOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliCidOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliPartLookupOrNull
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.hasWordTimedEntries
import moe.ouom.neriplayer.lyrics.parser.parsePlaybackLyricTimeline
import moe.ouom.neriplayer.lyrics.parser.alignSubtitleLyrics
import moe.ouom.neriplayer.lyrics.parser.parseEmbeddedPhoneticLyrics
import moe.ouom.neriplayer.lyrics.parser.isPlainPhonetic
import moe.ouom.neriplayer.lyrics.parser.timePlainPhonetic
import moe.ouom.neriplayer.lyrics.parser.resolveStoredLyricText
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.storage.source.lyricsCacheDirectory
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.http.isTransientHttp2StreamReset
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock

fun extractPreferredNeteaseLyricContent(rawResponse: String): String {
    val payload = JSONObject(rawResponse)
    val yrc: String = payload.optJSONObject("yrc")?.optString("lyric").orEmpty()
    if (yrc.isNotBlank()) {
        return yrc
    }
    return normalizeLegacyLrcTimestamps(
        payload.optJSONObject("lrc")?.optString("lyric").orEmpty()
    )
}

internal fun extractTranslatedNeteaseLyricContent(rawResponse: String): String {
    val payload = JSONObject(rawResponse)
    return payload.optJSONObject("ytlrc")?.optString("lyric")
        ?: payload.optJSONObject("tlyric")?.optString("lyric")
        ?: ""
}

internal fun extractRomanizedNeteaseLyricContent(rawResponse: String): String {
    val payload = JSONObject(rawResponse)
    return normalizeLegacyLrcTimestamps(
        payload.optJSONObject("romalrc")?.optString("lyric").orEmpty()
    )
}

data class NeteaseLyricsCacheEntry(
    val preferredLyricText: String,
    val translatedLyricText: String = "",
    val romanizedLyricText: String,
    val preferredLyricEntries: List<LyricEntry>,
    val translatedLyricEntries: List<LyricEntry>,
    val romanizedLyricEntries: List<LyricEntry>,
    val rawResponse: String = ""
)

internal enum class LocalLyricOverrideState {
    ABSENT,
    CLEARED,
    PRESENT
}

internal fun resolveLocalLyricOverrideState(rawLyric: String?): LocalLyricOverrideState {
    return when {
        rawLyric == null -> LocalLyricOverrideState.ABSENT
        rawLyric.isBlank() -> LocalLyricOverrideState.CLEARED
        else -> LocalLyricOverrideState.PRESENT
    }
}

internal fun resolveLocalFirstLyricText(
    localLyric: String?,
    storedLyric: String?,
    downloadedLyric: String?
): String? {
    return localLyric ?: storedLyric ?: downloadedLyric
}

internal fun resolveManagedDownloadFirstLyricText(
    localLyric: String?,
    storedLyric: String?,
    downloadedLyric: String?
): String? {
    return downloadedLyric ?: localLyric ?: storedLyric
}

fun resolveLyricTextForPlayback(
    isManagedLocalDownload: Boolean,
    localLyric: String?,
    storedLyric: String?,
    downloadedLyric: String?
): String? {
    return if (isManagedLocalDownload) {
        resolveManagedDownloadFirstLyricText(
            localLyric = localLyric,
            storedLyric = storedLyric,
            downloadedLyric = downloadedLyric
        )
    } else {
        resolveLocalFirstLyricText(
            localLyric = localLyric,
            storedLyric = storedLyric,
            downloadedLyric = downloadedLyric
        )
    }
}

internal fun shouldLoadRemoteLyrics(song: SongItem): Boolean = !song.isLocalSong() && !song.isExternalCatalogSong()

fun shouldReadManagedDownloadLyrics(
    song: SongItem,
    isManagedLocalDownload: Boolean
): Boolean {
    return !song.isLocalSong() || isManagedLocalDownload
}

private fun isManagedLocalLyricsSourceForSong(application: Application, song: SongItem): Boolean {
    if (!song.isLocalSong()) {
        return false
    }
    if (PlayerDependencies.downloads.hasDownloadedSongCached(song)) {
        return true
    }
    // 目录和 URI 线索只用于选择歌词侧载读取策略，不代表下载已经完成
    return PlayerDependencies.downloads.isLikelyManagedDownloadSongFast(application, song)
}

internal fun hasCollapsedLyricEntryTimeline(entries: List<LyricEntry>): Boolean {
    val contentEntries = entries.filter { it.text.isNotBlank() }
    if (contentEntries.size < 3) {
        return false
    }
    return contentEntries.asSequence()
        .map { it.startTimeMs }
        .distinct()
        .take(2)
        .count() < 2
}

data class YouTubeMusicLyricsCacheEntry(
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry> = emptyList(),
    val translationLookupComplete: Boolean = false,
    val externalMatchCacheKey: String? = null,
    val externalMatchSource: EditableLyricMatchSource? = null,
    val externalMatchDurationDeltaMs: Long = 0L
)

internal data class DurationMatchedExternalLyrics(
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry>,
    val source: EditableLyricMatchSource,
    val durationDeltaMs: Long,
    val romanizedLyrics: List<LyricEntry> = emptyList(),
    val neteaseSongId: Long? = null
)

data class PreferredLyricSourceResult(
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry> = emptyList(),
    val romanizedLyrics: List<LyricEntry> = emptyList(),
    val source: LyricSourcePreference
)

/** B 站 CC 字幕歌词的开关与轨道偏好 */
data class BiliSubtitleLyricsOptions(
    val enabled: Boolean = true,
    val preferredLanguage: String = "",
    val aiSubtitleAllowed: Boolean = true
)

fun shouldTryPreferredLyricSource(
    song: SongItem,
    preference: LyricSourcePreference
): Boolean = preference != LyricSourcePreference.Automatic &&
    !song.isLocalSong() &&
    // 电台没有歌词，也不拿它的名称和网址去问其他平台
    !song.isServerRadio() &&
    hasPreferredSourceFallback(song)

private fun hasPreferredSourceFallback(song: SongItem): Boolean {
    if (song.lyricSyncEdited == true) {
        return listOf(song.matchedLyric, song.matchedTranslatedLyric, song.matchedRomanizedLyric).any { it == null }
    }
    return resolveStoredLyricText(song.matchedLyric, song.originalLyric) != ""
}

internal fun shouldBlockExternalYouTubeMusicTranslation(rawLyric: String?): Boolean {
    return when (resolveLocalLyricOverrideState(rawLyric)) {
        LocalLyricOverrideState.ABSENT -> false
        LocalLyricOverrideState.CLEARED -> true
        LocalLyricOverrideState.PRESENT -> {
            extractPlainLyricsFromCollapsedTimedLyrics(rawLyric!!) == null
        }
    }
}

internal fun resolveYouTubeMusicTranslationCacheEntry(
    cached: YouTubeMusicLyricsCacheEntry?,
    externalLyrics: DurationMatchedExternalLyrics?
): YouTubeMusicLyricsCacheEntry? {
    if (cached != null) {
        if (cached.translatedLyrics.isNotEmpty() || cached.translationLookupComplete) {
            return cached
        }
        return cached.copy(translationLookupComplete = true)
    }
    return externalLyrics?.let { matchedLyrics ->
        YouTubeMusicLyricsCacheEntry(
            lyrics = matchedLyrics.lyrics,
            translatedLyrics = matchedLyrics.translatedLyrics,
            translationLookupComplete = true
        )
    }
}

internal fun sanitizeYouTubeMusicLyricsCacheEntry(
    entry: YouTubeMusicLyricsCacheEntry
): YouTubeMusicLyricsCacheEntry? {
    if (hasCollapsedLyricEntryTimeline(entry.lyrics)) {
        return null
    }
    if (!hasCollapsedLyricEntryTimeline(entry.translatedLyrics)) {
        return entry
    }
    return entry.copy(
        translatedLyrics = emptyList(),
        translationLookupComplete = false
    )
}

object PlayerLyricsProvider {
    internal interface NeteaseLyricsCacheStore {
        fun get(songId: Long): NeteaseLyricsCacheEntry?

        fun put(songId: Long, entry: NeteaseLyricsCacheEntry)
    }

    private class LruNeteaseLyricsCacheStore(
        private val cache: LruCache<Long, NeteaseLyricsCacheEntry>
    ) : NeteaseLyricsCacheStore {
        override fun get(songId: Long): NeteaseLyricsCacheEntry? = cache.get(songId)

        override fun put(songId: Long, entry: NeteaseLyricsCacheEntry) {
            cache.put(songId, entry)
        }
    }

    private val amllLyricsCache = AmllLyricsCache()
    private val preferredLyricSourceCache = LruCache<String, PreferredLyricSourceResult>(40)
    // CC 字幕本身随视频固定，只缓存解析后的歌词行，避免重复拉取字幕文件
    private val biliSubtitleLyricsCache = androidx.collection.LruCache<String, BiliSubtitleLyrics>(24)

    // 记录原文来自 CC 字幕的歌曲，翻译行只在原文确实来自 CC 时加载
    private val biliCcOriginalSongs = androidx.collection.LruCache<String, Boolean>(32)

    // 搜索与列表歌曲常缺少 cid, 记录音频解析会为它选中的分 P, 让字幕缓存可以复用
    private val biliResolvedCidCache = androidx.collection.LruCache<BiliPartLookup, Long>(64)

    private val neteaseRefreshInFlight = ConcurrentHashMap.newKeySet<Long>()
    private val neteaseColdLoadLocks = ConcurrentHashMap<Long, Mutex>()
    private val neteaseLyricFiles = NeteaseLyricFiles()
    private val neteaseLyricChecks = NeteaseLyricChecks()
    private val lyricsCacheGeneration = AtomicLong(0L)
    private val lyricsCacheStateLock = ReentrantReadWriteLock()

    private fun parseBestLyricEntries(rawLyric: String): List<LyricEntry> {
        return parsePlaybackLyricTimeline(rawLyric)
    }

    internal fun clearAmllLyricsCache() {
        amllLyricsCache.clear()
    }

    internal fun clearLyricsCaches() {
        withLyricsCacheWriteLock {
            biliCcOriginalSongs.evictAll()
            biliResolvedCidCache.evictAll()
            lyricsCacheGeneration.incrementAndGet()
            neteaseLyricChecks.clear()
            amllLyricsCache.clear()
            preferredLyricSourceCache.evictAll()
            clearServerLyricsCache()
            biliSubtitleLyricsCache.evictAll()
            BiliSubtitleLyricsLoader.clearCachedTracks()
            LocalMediaSupport.clearLyricsLookupCache()
        }
    }

    fun clearLyricsCaches(
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>,
        ytMusicLyricsCache: LruCache<String, YouTubeMusicLyricsCacheEntry>
    ) {
        withLyricsCacheWriteLock {
            biliCcOriginalSongs.evictAll()
            biliResolvedCidCache.evictAll()
            lyricsCacheGeneration.incrementAndGet()
            neteaseLyricChecks.clear()
            amllLyricsCache.clear()
            preferredLyricSourceCache.evictAll()
            clearServerLyricsCache()
            biliSubtitleLyricsCache.evictAll()
            BiliSubtitleLyricsLoader.clearCachedTracks()
            LocalMediaSupport.clearLyricsLookupCache()
            neteaseLyricsCache.evictAll()
            ytMusicLyricsCache.evictAll()
        }
    }

    fun clearPersistentLyricCache(application: Application) {
        withLyricsCacheWriteLock {
            lyricsCacheGeneration.incrementAndGet()
            neteaseLyricChecks.clear()
            biliCcOriginalSongs.evictAll()
            biliResolvedCidCache.evictAll()
            biliSubtitleLyricsCache.evictAll()
            BiliSubtitleLyricsLoader.clearCachedTracks()
            runCatching {
                lyricsCacheDirectory(application).deleteRecursively()
            }.onFailure {
                NPLogger.w("NERI-PlayerManager", "清理歌词缓存失败", it)
            }
        }
    }

    private fun <T> withLyricsCacheReadLock(block: () -> T): T {
        val lock = lyricsCacheStateLock.readLock()
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }

    private fun <T> withLyricsCacheWriteLock(block: () -> T): T {
        val lock = lyricsCacheStateLock.writeLock()
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }

    fun currentLyricsCacheGeneration(): Long {
        return withLyricsCacheReadLock { lyricsCacheGeneration.get() }
    }

    private fun buildYouTubeMusicLyricsCacheKey(song: SongItem): String {
        return "${song.id}:external-lyrics-v4"
    }

    internal fun buildYouTubeMusicExternalLyricMatchCacheKey(song: SongItem): String {
        return buildString {
            append(song.stableKey())
            append('|')
            append(song.name.trim())
            append('|')
            append(song.artist.trim())
            append('|')
            append(song.album.trim())
            append('|')
            append(song.durationMs)
            append("|sources=")
            append(automaticYouTubeExternalLyricSourceOrder.joinToString(",") { it.name })
        }
    }

    private fun getUsableYouTubeMusicLyricsCacheEntry(
        cacheKey: String,
        ytMusicLyricsCache: LruCache<String, YouTubeMusicLyricsCacheEntry>
    ): YouTubeMusicLyricsCacheEntry? {
        val cached = ytMusicLyricsCache.get(cacheKey) ?: return null
        val sanitized = sanitizeYouTubeMusicLyricsCacheEntry(cached)
        if (sanitized == null) {
            ytMusicLyricsCache.remove(cacheKey)
            NPLogger.w("NERI-PlayerManager", "Discarded cached collapsed YouTube lyrics")
            return null
        }
        if (sanitized == cached) {
            return cached
        }
        ytMusicLyricsCache.put(cacheKey, sanitized)
        NPLogger.w("NERI-PlayerManager", "Discarded cached collapsed YouTube lyric translation")
        return sanitized
    }

    private fun parseRemoteLyricEntriesOrEmpty(
        rawLyric: String,
        logPrefix: String
    ): List<LyricEntry> {
        if (rawLyric.isBlank()) {
            return emptyList()
        }
        return parseSafeLyricEntries(
            rawLyric = rawLyric,
            durationMs = 0L,
            logPrefix = logPrefix
        ).orEmpty()
    }

    private fun logNeteaseLyricLoadFailure(operation: String, error: Exception) {
        if (error.isTransientHttp2StreamReset()) {
            NPLogger.w(
                "NERI-PlayerManager",
                "$operation skipped after transient HTTP/2 reset: ${error.message.orEmpty()}"
            )
            return
        }
        NPLogger.e("NERI-PlayerManager", "$operation failed", error)
    }

    internal fun buildNeteaseLyricsCacheEntry(rawResponse: String): NeteaseLyricsCacheEntry {
        val preferredLyric = extractPreferredNeteaseLyricContent(rawResponse)
        val translatedLyric = extractTranslatedNeteaseLyricContent(rawResponse)
        val romanizedLyric = extractRomanizedNeteaseLyricContent(rawResponse)
        return NeteaseLyricsCacheEntry(
            preferredLyricText = preferredLyric,
            translatedLyricText = translatedLyric,
            romanizedLyricText = romanizedLyric,
            preferredLyricEntries = parseRemoteLyricEntriesOrEmpty(
                rawLyric = preferredLyric,
                logPrefix = "网易云原文歌词解析失败"
            ),
            translatedLyricEntries = parseRemoteLyricEntriesOrEmpty(
                rawLyric = translatedLyric,
                logPrefix = "网易云翻译歌词解析失败"
            ),
            romanizedLyricEntries = parseRemoteLyricEntriesOrEmpty(
                rawLyric = romanizedLyric,
                logPrefix = "网易云音译歌词解析失败"
            ),
            rawResponse = rawResponse
        )
    }

    internal suspend fun getOrLoadNeteaseLyricsCacheEntry(
        songId: Long,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>,
        loader: suspend (Long) -> String
    ): NeteaseLyricsCacheEntry {
        return getOrLoadNeteaseLyricsCacheEntry(
            songId = songId,
            neteaseLyricsCache = LruNeteaseLyricsCacheStore(neteaseLyricsCache),
            loader = loader
        )
    }

    internal suspend fun getOrLoadNeteaseLyricsCacheEntry(
        songId: Long,
        neteaseLyricsCache: NeteaseLyricsCacheStore,
        loader: suspend (Long) -> String
    ): NeteaseLyricsCacheEntry {
        neteaseLyricsCache.get(songId)?.let { cached ->
            NPLogger.d("NERI-PlayerManager", "Using cached NetEase lyrics for songId=$songId")
            scheduleNeteaseLyricsRefresh(songId, cached, neteaseLyricsCache, loader)
            return cached
        }

        val loadLock = neteaseColdLoadLocks.computeIfAbsent(songId) { Mutex() }
        return try {
            loadLock.withLock {
                neteaseLyricsCache.get(songId)?.let { return@withLock it }

                val persistedGeneration = currentLyricsCacheGeneration()
                val persisted = readPersistedNeteaseLyricsEntry(songId)
                if (
                    persisted != null &&
                    currentLyricsCacheGeneration() == persistedGeneration &&
                    writeNeteaseLyricsEntryIfCurrent(
                        songId = songId,
                        cache = neteaseLyricsCache,
                        entry = persisted,
                        expectedGeneration = persistedGeneration
                    )
                ) {
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "Using persisted NetEase lyrics for songId=$songId"
                    )
                    scheduleNeteaseLyricsRefresh(songId, persisted, neteaseLyricsCache, loader)
                    return@withLock persisted
                }

                val generation = currentLyricsCacheGeneration()
                val entry = buildNeteaseLyricsCacheEntry(loader(songId))
                if (
                    writeNeteaseLyricsEntryIfCurrent(
                        songId = songId,
                        cache = neteaseLyricsCache,
                        entry = entry,
                        expectedGeneration = generation
                    )
                ) {
                    neteaseLyricChecks.record(songId)
                }
                entry
            }
        } finally {
            if (!loadLock.isLocked) {
                neteaseColdLoadLocks.remove(songId, loadLock)
            }
        }
    }

    private fun scheduleNeteaseLyricsRefresh(
        songId: Long,
        cached: NeteaseLyricsCacheEntry,
        cache: NeteaseLyricsCacheStore,
        loader: suspend (Long) -> String
    ) {
        if (!PlayerDependencies.isInitialized() || neteaseLyricChecks.isRecent(songId)) {
            return
        }
        if (!neteaseRefreshInFlight.add(songId)) {
            return
        }
        val generation = currentLyricsCacheGeneration()
        PlayerDependencies.launchBackgroundIo {
            try {
                val refreshed = buildNeteaseLyricsCacheEntry(loader(songId))
                if (sameNeteaseLyrics(cached, refreshed)) {
                    if (isNeteaseLyricReply(refreshed.rawResponse)) neteaseLyricChecks.record(songId)
                } else if (
                    writeNeteaseLyricsEntryIfCurrent(
                        songId = songId,
                        cache = cache,
                        entry = refreshed,
                        expectedGeneration = generation
                    )
                ) {
                    neteaseLyricChecks.record(songId)
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "Updated NetEase lyric cache for songId=$songId"
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logNeteaseLyricLoadFailure("refreshNeteaseLyrics", error)
            } finally {
                neteaseRefreshInFlight.remove(songId)
            }
        }
    }

    private fun sameNeteaseLyrics(
        first: NeteaseLyricsCacheEntry,
        second: NeteaseLyricsCacheEntry
    ): Boolean {
        return first.preferredLyricText == second.preferredLyricText &&
            first.translatedLyricText == second.translatedLyricText &&
            first.romanizedLyricText == second.romanizedLyricText &&
            first.preferredLyricEntries == second.preferredLyricEntries &&
            first.translatedLyricEntries == second.translatedLyricEntries &&
            first.romanizedLyricEntries == second.romanizedLyricEntries
    }

    private fun persistedNeteaseLyricsFile(songId: Long): File {
        return neteaseLyricFiles.file(lyricsCacheDirectory(PlayerDependencies.applicationContext), songId)
    }

    private fun writeNeteaseLyricsEntryIfCurrent(
        songId: Long,
        cache: NeteaseLyricsCacheStore,
        entry: NeteaseLyricsCacheEntry,
        expectedGeneration: Long
    ): Boolean {
        if (!isNeteaseLyricReply(entry.rawResponse)) return false
        return withLyricsCacheWriteLock {
            if (lyricsCacheGeneration.get() != expectedGeneration) {
                false
            } else {
                cache.put(songId, entry)
                persistNeteaseLyricsEntry(songId, entry)
                true
            }
        }
    }

    internal fun readPersistedNeteaseLyricsEntry(songId: Long): NeteaseLyricsCacheEntry? {
        if (!PlayerDependencies.isInitialized()) {
            return null
        }
        return withLyricsCacheReadLock {
            val file = persistedNeteaseLyricsFile(songId)
            if (!file.isFile || file.length() <= 0L) {
                return@withLyricsCacheReadLock null
            }
            runCatching {
                buildNeteaseLyricsCacheEntry(file.readText(Charsets.UTF_8))
            }.onFailure {
                NPLogger.w("NERI-PlayerManager", "读取持久化歌词缓存失败: songId=$songId", it)
            }.getOrNull()
        }
    }

    private fun persistNeteaseLyricsEntry(
        songId: Long,
        entry: NeteaseLyricsCacheEntry
    ) {
        if (entry.rawResponse.isBlank() || !PlayerDependencies.isInitialized()) {
            return
        }
        runCatching {
            val directory = lyricsCacheDirectory(PlayerDependencies.applicationContext)
            neteaseLyricFiles.write(directory, songId, entry.rawResponse)
            if (neteaseLyricFiles.trimDue()) {
                // 整个清理都占着写锁，正在读的歌词不会读到一半被删
                PlayerDependencies.launchBackgroundIo { withLyricsCacheWriteLock { neteaseLyricFiles.trim(directory) } }
            }
        }.onFailure {
            NPLogger.w("NERI-PlayerManager", "写入持久化歌词缓存失败: songId=$songId", it)
        }
    }

    private suspend fun getCachedNeteaseLyricsEntry(
        songId: Long,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
    ): NeteaseLyricsCacheEntry {
        return getOrLoadNeteaseLyricsCacheEntry(songId, neteaseLyricsCache) { id ->
            neteaseClient.getLyricNew(id)
        }
    }

    internal fun parseLocalLyricOverride(
        rawLyric: String?,
        durationMs: Long,
        logPrefix: String
    ): List<LyricEntry>? {
        return when (resolveLocalLyricOverrideState(rawLyric)) {
            LocalLyricOverrideState.ABSENT -> null
            LocalLyricOverrideState.CLEARED -> emptyList()
            LocalLyricOverrideState.PRESENT -> parseSafeLyricEntries(
                rawLyric = rawLyric!!,
                durationMs = durationMs,
                logPrefix = logPrefix
            )
        }
    }

    internal fun parseConfirmedUserLyricEntries(song: SongItem, text: String?): List<LyricEntry>? {
        if (song.lyricSyncEdited != true || text == null) return null
        // 确认编辑的空串表示清空，解析失败也不能让来源缓存覆盖用户分轨
        return parseLocalLyricOverride(text, song.durationMs, "用户编辑歌词解析失败").orEmpty()
    }

    /** 音译可能只有文字，这时跟着 [original] 取时间；带时间却没通过解析的返回 null，不能换个方式放行 */
    private suspend fun parseRomanizedOverride(
        text: String?,
        durationMs: Long,
        logPrefix: String,
        original: suspend () -> List<LyricEntry>
    ): List<LyricEntry>? {
        val parsed = parseLocalLyricOverride(text, durationMs, logPrefix)
        if (parsed == null || parsed.isNotEmpty() || text.isNullOrBlank()) return parsed
        // 原文可能要联网读取，确定用得上再读
        if (!isPlainPhonetic(text)) return emptyList()
        return timePlainPhonetic(text, original()).takeUnless(::hasCollapsedLyricEntryTimeline).orEmpty()
    }

    internal suspend fun confirmedRomanizedLyrics(
        song: SongItem,
        original: suspend () -> List<LyricEntry>
    ): List<LyricEntry>? {
        val text = song.matchedRomanizedLyric
        if (song.lyricSyncEdited != true || text == null) return null
        return parseRomanizedOverride(text, song.durationMs, "用户编辑音译解析失败", original).orEmpty()
    }

    private fun parseSafeLyricEntries(
        rawLyric: String,
        durationMs: Long,
        logPrefix: String
    ): List<LyricEntry>? {
        val recoveredPlainLyrics = extractPlainLyricsFromCollapsedTimedLyrics(rawLyric)
        if (recoveredPlainLyrics != null) {
            if (durationMs <= 0L) {
                NPLogger.w("NERI-PlayerManager", "$logPrefix: 已拒绝伪同步歌词")
                return null
            }
            NPLogger.w("NERI-PlayerManager", "$logPrefix: 已将伪同步歌词降级为普通歌词")
            return convertPlainLyricsToEntries(recoveredPlainLyrics, durationMs)
        }
        return try {
            parseBestLyricEntries(rawLyric).takeUnless(::hasCollapsedLyricEntryTimeline)
        } catch (error: Exception) {
            NPLogger.w("NERI-PlayerManager", "$logPrefix: length=${rawLyric.length}", error)
            null
        }
    }

    private fun parseMatchedExternalLyricEntries(
        rawLyric: String,
        durationMs: Long,
        logPrefix: String
    ): List<LyricEntry> {
        parseSafeLyricEntries(
            rawLyric = rawLyric,
            durationMs = durationMs,
            logPrefix = logPrefix
        )?.takeIf { it.isNotEmpty() }?.let { return it }
        if (hasLrcTimestamp(rawLyric) || rawLyric.trimStart().startsWith("<")) {
            return emptyList()
        }
        return convertPlainLyricsToEntries(rawLyric, durationMs)
    }

    suspend fun getNeteaseLyrics(
        songId: Long,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
    ): List<LyricEntry> {
        return withContext(Dispatchers.IO) {
            try {
                getCachedNeteaseLyricsEntry(songId, neteaseClient, neteaseLyricsCache)
                    .preferredLyricEntries
            } catch (error: Exception) {
                logNeteaseLyricLoadFailure("getNeteaseLyrics", error)
                LyricLoadFailure.note()
                emptyList()
            }
        }
    }

    suspend fun getNeteaseTranslatedLyrics(
        songId: Long,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
    ): List<LyricEntry> {
        return withContext(Dispatchers.IO) {
            try {
                getCachedNeteaseLyricsEntry(songId, neteaseClient, neteaseLyricsCache)
                    .translatedLyricEntries
            } catch (error: Exception) {
                logNeteaseLyricLoadFailure("getNeteaseTranslatedLyrics", error)
                emptyList()
            }
        }
    }

    suspend fun getNeteaseRomanizedLyrics(
        songId: Long,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
    ): List<LyricEntry> {
        return withContext(Dispatchers.IO) {
            try {
                getCachedNeteaseLyricsEntry(songId, neteaseClient, neteaseLyricsCache)
                    .romanizedLyricEntries
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logNeteaseLyricLoadFailure("getNeteaseRomanizedLyrics", error)
                emptyList()
            }
        }
    }

    suspend fun getPreferredNeteaseLyricContent(
        songId: Long,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
    ): String {
        return withContext(Dispatchers.IO) {
            try {
                getCachedNeteaseLyricsEntry(songId, neteaseClient, neteaseLyricsCache)
                    .preferredLyricText
            } catch (error: Exception) {
                logNeteaseLyricLoadFailure("getPreferredNeteaseLyricContent", error)
                ""
            }
        }
    }

    suspend fun getPreferredNeteaseRomanizedLyricContent(
        songId: Long,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
    ): String {
        return withContext(Dispatchers.IO) {
            try {
                getCachedNeteaseLyricsEntry(songId, neteaseClient, neteaseLyricsCache)
                    .romanizedLyricText
            } catch (error: Exception) {
                logNeteaseLyricLoadFailure("getPreferredNeteaseRomanizedLyricContent", error)
                ""
            }
        }
    }

    suspend fun getTranslatedLyrics(
        song: SongItem,
        application: Application,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>,
        editableLyricsMatcher: EditableLyricsMatcher,
        preferWordTimedLyrics: Boolean,
        defaultLyricSource: LyricSourcePreference,
        ytMusicLyricsCache: LruCache<String, YouTubeMusicLyricsCacheEntry>,
        biliSourceTag: String,
        biliClient: BiliClient,
        biliSubtitleOptions: BiliSubtitleLyricsOptions
    ): List<LyricEntry> {
        return withContext(Dispatchers.IO) {
            parseConfirmedUserLyricEntries(song, song.matchedTranslatedLyric)?.let { return@withContext it }
            tryGetPreferredLyricSourceResult(
                song = song,
                preference = defaultLyricSource,
                preferWordTimed = preferWordTimedLyrics,
                editableLyricsMatcher = editableLyricsMatcher,
                neteaseClient = neteaseClient,
                neteaseLyricsCache = neteaseLyricsCache
            )?.let { return@withContext it.translatedLyrics }
            val isYouTubeMusicTrack = isYouTubeMusicSong(song)
            val isManagedLocalDownload = isManagedLocalLyricsSourceForSong(application, song)
            val canReadManagedDownloadLyrics = shouldReadManagedDownloadLyrics(
                song = song,
                isManagedLocalDownload = isManagedLocalDownload
            )
            val managedLyrics = if (isManagedLocalDownload) {
                PlayerDependencies.downloads.getLyricsBundleFast(
                    context = application,
                    song = song,
                    allowColdSafProbe = false
                )
            } else {
                null
            }
            val localLyrics = if (song.isLocalSong() && !isManagedLocalDownload) {
                LocalMediaSupport.inspectLyricsFast(
                    context = application,
                    song = song,
                    includeEmbeddedFallback = true
                )
            } else {
                null
            }
            val localTranslatedLyric = localLyrics?.translatedLyric
            val storedTranslatedLyric = resolveStoredLyricText(
                currentLyric = song.matchedTranslatedLyric,
                legacyLyric = song.originalTranslatedLyric
            )
            val downloadedTranslatedLyric = when {
                managedLyrics != null -> managedLyrics.translatedLyric
                canReadManagedDownloadLyrics -> {
                    PlayerDependencies.downloads.getTranslatedLyricContent(application, song)
                }
                else -> null
            }
            val selectedTranslatedLyric = resolveLyricTextForPlayback(
                isManagedLocalDownload = isManagedLocalDownload,
                localLyric = localTranslatedLyric,
                storedLyric = storedTranslatedLyric,
                downloadedLyric = downloadedTranslatedLyric
            )
            val deferredStoredTranslation = if (isYouTubeMusicTrack) {
                storedTranslatedLyric?.let(::extractPlainLyricsFromCollapsedTimedLyrics)
            } else {
                null
            }
            if (localTranslatedLyric != null) {
                parseLocalLyricOverride(
                    rawLyric = localTranslatedLyric,
                    durationMs = song.durationMs,
                    logPrefix = "本地翻译歌词解析失败"
                )?.let { return@withContext it }
            } else if (deferredStoredTranslation == null) {
                parseLocalLyricOverride(
                    rawLyric = selectedTranslatedLyric,
                    durationMs = song.durationMs,
                    logPrefix = "本地翻译歌词解析失败"
                )?.let { return@withContext it }
            } else {
                NPLogger.w("NERI-PlayerManager", "已忽略 YouTube 全零翻译时间轴: ${song.name}")
            }
            val deferredDownloadedTranslation = if (isYouTubeMusicTrack) {
                downloadedTranslatedLyric?.let(::extractPlainLyricsFromCollapsedTimedLyrics)
            } else {
                null
            }
            if (deferredDownloadedTranslation == null) {
                parseLocalLyricOverride(
                    rawLyric = downloadedTranslatedLyric,
                    durationMs = song.durationMs,
                    logPrefix = "本地翻译歌词读取失败"
                )?.let { return@withContext it }
            } else {
                NPLogger.w("NERI-PlayerManager", "已忽略下载的 YouTube 全零翻译时间轴: ${song.name}")
            }

            if (song.isExternalCatalogSong()) return@withContext resolveServerTranslatedLyrics(song, application, preferWordTimedLyrics, editableLyricsMatcher)
            if (!shouldLoadRemoteLyrics(song)) return@withContext emptyList()
            if (isYouTubeMusicTrack) {
                val storedLyric = resolveStoredLyricText(
                    currentLyric = song.matchedLyric,
                    legacyLyric = song.originalLyric
                )
                val downloadedLyric = if (canReadManagedDownloadLyrics) {
                    PlayerDependencies.downloads.getLyricContent(application, song)
                } else {
                    null
                }
                if (
                    shouldBlockExternalYouTubeMusicTranslation(storedLyric) ||
                    shouldBlockExternalYouTubeMusicTranslation(downloadedLyric)
                ) {
                    return@withContext emptyList()
                }
                return@withContext getYouTubeMusicTranslatedLyrics(
                    song = song,
                    editableLyricsMatcher = editableLyricsMatcher,
                    ytMusicLyricsCache = ytMusicLyricsCache
                )
            }

            if (isBiliSubtitleSource(song, biliSourceTag)) {
                // 只有原文也取自 CC 字幕时，另一语种轨道才是这份歌词的翻译行
                if (biliSubtitleOptions.enabled && isBiliCcOriginal(song)) {
                    val subtitleLyrics = loadBiliSubtitleLyrics(
                        song = song,
                        biliClient = biliClient,
                        options = biliSubtitleOptions
                    )
                    if (subtitleLyrics.translatedLyrics.isNotEmpty()) {
                        return@withContext subtitleLyrics.translatedLyrics
                    }
                }
                return@withContext when (song.matchedLyricSource) {
                    MusicPlatform.CLOUD_MUSIC -> {
                        val matchedId = song.matchedSongId?.toLongOrNull()
                        if (matchedId != null) {
                            getNeteaseTranslatedLyrics(
                                matchedId,
                                neteaseClient,
                                neteaseLyricsCache
                            )
                        } else {
                            emptyList()
                        }
                    }
                    else -> emptyList()
                }
            }

            when (song.matchedLyricSource) {
                null,
                MusicPlatform.CLOUD_MUSIC -> getNeteaseTranslatedLyrics(
                    song.id,
                    neteaseClient,
                    neteaseLyricsCache
                )
                else -> emptyList()
            }
        }
    }

    suspend fun getRomanizedLyrics(
        song: SongItem,
        application: Application,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>,
        editableLyricsMatcher: EditableLyricsMatcher,
        preferWordTimedLyrics: Boolean,
        defaultLyricSource: LyricSourcePreference,
        amllLyricsEnabled: Boolean = true,
        original: suspend () -> List<LyricEntry>
    ): List<LyricEntry> {
        return withContext(Dispatchers.IO) {
            confirmedRomanizedLyrics(song, original)?.let { return@withContext it }
            tryGetPreferredLyricSourceResult(
                song = song,
                preference = defaultLyricSource,
                preferWordTimed = preferWordTimedLyrics,
                editableLyricsMatcher = editableLyricsMatcher,
                neteaseClient = neteaseClient,
                neteaseLyricsCache = neteaseLyricsCache
            )?.let { return@withContext it.romanizedLyrics }
            val isManagedLocalDownload = isManagedLocalLyricsSourceForSong(application, song)
            val canReadManagedDownloadLyrics = shouldReadManagedDownloadLyrics(
                song = song,
                isManagedLocalDownload = isManagedLocalDownload
            )
            val managedLyrics = if (isManagedLocalDownload) {
                PlayerDependencies.downloads.getLyricsBundleFast(
                    context = application,
                    song = song,
                    allowColdSafProbe = false
                )
            } else {
                null
            }
            val localRomanizedLyric = if (song.isLocalSong() && !isManagedLocalDownload) {
                LocalMediaSupport.inspectLyricsFast(
                    context = application,
                    song = song,
                    includeEmbeddedFallback = true
                ).romanizedLyric
            } else {
                null
            }
            localRomanizedLyric?.let { rawLyric ->
                parseRomanizedOverride(rawLyric, song.durationMs, "本地音译歌词读取失败", original)
                    ?.let { return@withContext it }
            }
            val downloadedRomanizedLyric = when {
                managedLyrics != null -> managedLyrics.romanizedLyric
                canReadManagedDownloadLyrics -> {
                    PlayerDependencies.downloads.getRomanizedLyricContent(application, song)
                }
                else -> null
            }
            downloadedRomanizedLyric?.let { rawLyric ->
                parseRomanizedOverride(rawLyric, song.durationMs, "本地音译歌词读取失败", original)
                    ?.let { return@withContext it }
            }
            val storedRomanizedLyric = resolveStoredLyricText(song.matchedRomanizedLyric, song.originalRomanizedLyric)
            parseRomanizedOverride(storedRomanizedLyric, song.durationMs, "已存音译歌词读取失败", original)
                ?.let { return@withContext it }
            if (song.isExternalCatalogSong()) return@withContext resolveServerRomanizedLyrics(song, application, preferWordTimedLyrics, editableLyricsMatcher, neteaseClient, neteaseLyricsCache)
            if (!shouldLoadRemoteLyrics(song)) {
                return@withContext emptyList()
            }
            val embedded = parseEmbeddedPhoneticLyrics(
                resolveStoredLyricText(song.matchedLyric, song.originalLyric).orEmpty()
            )
            if (embedded.isNotEmpty()) return@withContext embedded
            if (amllLyricsEnabled && preferWordTimedLyrics &&
                resolveStoredLyricText(song.matchedLyric, song.originalLyric) == null
            ) {
                val cachedAmll = amllLyricsCache.cached(song, requireDurationMatch = false)
                cachedAmll?.romanized?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
            }
            loadNeteaseRomanizedFallback(song, preferWordTimedLyrics, editableLyricsMatcher, neteaseClient, neteaseLyricsCache)
        }
    }

    suspend fun getLyrics(
        song: SongItem,
        application: Application,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>,
        youtubeMusicClient: YouTubeMusicClient,
        lrcLibClient: LrcLibLyricsRepository,
        editableLyricsMatcher: EditableLyricsMatcher,
        amllTtmlClient: AmllLyricsRepository,
        amllLyricsEnabled: Boolean,
        preferWordTimedLyrics: Boolean,
        defaultLyricSource: LyricSourcePreference,
        ytMusicLyricsCache: LruCache<String, YouTubeMusicLyricsCacheEntry>,
        biliSourceTag: String,
        biliClient: BiliClient,
        biliSubtitleOptions: BiliSubtitleLyricsOptions
    ): List<LyricEntry> {
        val isBiliSong = isBiliSubtitleSource(song, biliSourceTag)
        val cacheGeneration = currentLyricsCacheGeneration()
        var biliSubtitles: BiliSubtitleLyrics? = null
        val lyrics = withContext(Dispatchers.IO) {
            parseConfirmedUserLyricEntries(song, song.matchedLyric)?.let { return@withContext it }
            tryGetPreferredLyricSourceResult(
                song = song,
                preference = defaultLyricSource,
                preferWordTimed = preferWordTimedLyrics,
                editableLyricsMatcher = editableLyricsMatcher,
                neteaseClient = neteaseClient,
                neteaseLyricsCache = neteaseLyricsCache
            )?.let { return@withContext it.lyrics }
            val isYouTubeMusicTrack = isYouTubeMusicSong(song)
            val isManagedLocalDownload = isManagedLocalLyricsSourceForSong(application, song)
            val canReadManagedDownloadLyrics = shouldReadManagedDownloadLyrics(
                song = song,
                isManagedLocalDownload = isManagedLocalDownload
            )
            val managedLyrics = if (isManagedLocalDownload) {
                PlayerDependencies.downloads.getLyricsBundleFast(
                    context = application,
                    song = song,
                    allowColdSafProbe = false
                )
            } else {
                null
            }
            val localLyric = if (song.isLocalSong() && !isManagedLocalDownload) {
                LocalMediaSupport.inspectLyricsFast(
                    context = application,
                    song = song,
                    includeEmbeddedFallback = true
                ).lyric
            } else {
                null
            }
            val storedLyric = resolveStoredLyricText(
                currentLyric = song.matchedLyric,
                legacyLyric = song.originalLyric
            )
            val downloadedLyric = when {
                managedLyrics != null -> managedLyrics.lyric
                canReadManagedDownloadLyrics -> {
                    PlayerDependencies.downloads.getLyricContent(application, song)
                }
                else -> null
            }
            val selectedLyric = resolveLyricTextForPlayback(
                isManagedLocalDownload = isManagedLocalDownload,
                localLyric = localLyric,
                storedLyric = storedLyric,
                downloadedLyric = downloadedLyric
            )
            var deferredCollapsedLyrics: String? = null
            when (resolveLocalLyricOverrideState(selectedLyric)) {
                LocalLyricOverrideState.CLEARED -> return@withContext emptyList()
                LocalLyricOverrideState.PRESENT -> {
                    val recoveredPlainLyrics = if (isYouTubeMusicTrack) {
                        extractPlainLyricsFromCollapsedTimedLyrics(selectedLyric!!)
                    } else {
                        null
                    }
                    if (recoveredPlainLyrics != null) {
                        deferredCollapsedLyrics = recoveredPlainLyrics
                        NPLogger.w("NERI-PlayerManager", "已暂缓 YouTube 全零歌词时间轴: ${song.name}")
                    } else {
                        parseLocalLyricOverride(
                            rawLyric = selectedLyric,
                            durationMs = song.durationMs,
                            logPrefix = "匹配歌词解析失败"
                        )?.let { entries ->
                            return@withContext entries
                        }
                    }
                }
                LocalLyricOverrideState.ABSENT -> Unit
            }
            val recoveredDownloadedPlainLyrics = if (isYouTubeMusicTrack) {
                downloadedLyric?.let(::extractPlainLyricsFromCollapsedTimedLyrics)
            } else {
                null
            }
            if (recoveredDownloadedPlainLyrics != null) {
                deferredCollapsedLyrics = deferredCollapsedLyrics ?: recoveredDownloadedPlainLyrics
                NPLogger.w("NERI-PlayerManager", "已暂缓下载的 YouTube 全零歌词时间轴: ${song.name}")
            } else {
                parseLocalLyricOverride(
                    rawLyric = downloadedLyric,
                    durationMs = song.durationMs,
                    logPrefix = "本地歌词读取失败"
                )?.let { entries ->
                    if (entries.isEmpty()) {
                        return@withContext emptyList()
                    }
                    return@withContext entries
                }
            }
            if (song.isExternalCatalogSong()) return@withContext resolveServerLyrics(song, preferWordTimedLyrics, editableLyricsMatcher).lyrics
            if (song.isLocalSong()) {
                return@withContext emptyList()
            }
            if (isYouTubeMusicTrack) {
                return@withContext getYouTubeMusicLyrics(
                    song = song,
                    youtubeMusicClient = youtubeMusicClient,
                    lrcLibClient = lrcLibClient,
                    editableLyricsMatcher = editableLyricsMatcher,
                    preferWordTimedLyrics = preferWordTimedLyrics,
                    ytMusicLyricsCache = ytMusicLyricsCache,
                    fallbackPlainLyrics = deferredCollapsedLyrics
                )
            }

            val platformLyrics = when {
                isBiliSong ->
                    if (biliSubtitleOptions.enabled) {
                        val subtitleLyrics = loadBiliSubtitleLyrics(
                            song = song,
                            biliClient = biliClient,
                            options = biliSubtitleOptions
                        )
                        biliSubtitles = subtitleLyrics
                        subtitleLyrics.lyrics
                    } else {
                        emptyList()
                    }
                song.matchedLyricSource == MusicPlatform.QQ_MUSIC -> emptyList()
                song.matchedLyricSource == MusicPlatform.CLOUD_MUSIC -> {
                    val matchedId = song.matchedSongId?.toLongOrNull() ?: song.id
                    getNeteaseLyrics(matchedId, neteaseClient, neteaseLyricsCache)
                }
                else -> getNeteaseLyrics(song.id, neteaseClient, neteaseLyricsCache)
            }

            if (biliSubtitles?.lyrics?.isNotEmpty() == true ||
                !preferWordTimedLyrics ||
                platformLyrics.hasWordTimedEntries() ||
                !amllLyricsEnabled
            ) {
                amllLyricsCache.forget(song, requireDurationMatch = false)
                platformLyrics
            } else {
                amllLyricsCache.load(
                    song = song,
                    repository = amllTtmlClient,
                    requireDurationMatch = false
                ).ifEmpty { platformLyrics }
            }
        }
        if (isBiliSong) publishBiliOriginalSource(song, cacheGeneration, biliSubtitles, lyrics)
        return lyrics
    }

    /**
     * 新原文确认后才切换来源, 并发读取仍使用已经发布的原文来源。
     * [subtitles] 为 null 表示这次没有读 CC 字幕, 原文由别的来源决定
     */
    internal fun publishBiliOriginalSource(
        song: SongItem,
        cacheGeneration: Long,
        subtitles: BiliSubtitleLyrics?,
        lyrics: List<LyricEntry>
    ) {
        if (subtitles?.reusedAfterFailure == true) return
        // 字幕没读到、也没有别的歌词顶上, 其他界面正在显示的 CC 歌词仍然有效
        if (subtitles != null && lyrics.isEmpty() && !subtitles.confirmedAbsent) return
        withLyricsCacheWriteLock {
            // 清缓存之前发起的请求不能覆盖之后已经发布的来源
            if (lyricsCacheGeneration.get() == cacheGeneration) {
                markBiliCcOriginal(song, fromCc = subtitles?.lyrics?.isNotEmpty() == true)
            }
        }
    }

    /**
     * 用 B 站 CC 字幕充当歌词。读取失败时沿用其他界面刚发布的字幕，都没有时返回空结果，保持原有的无歌词表现。
     */
    internal suspend fun loadBiliSubtitleLyrics(
        song: SongItem,
        biliClient: BiliClient,
        options: BiliSubtitleLyricsOptions = BiliSubtitleLyricsOptions()
    ): BiliSubtitleLyrics {
        if (!options.enabled) return BiliSubtitleLyrics()
        val cacheGeneration = currentLyricsCacheGeneration()
        val cacheKey = { cid: Long? ->
            biliSubtitleLyricsCacheKey(song, cid)?.let { "$it|${options.preferredLanguage}|${options.aiSubtitleAllowed}" }
        }
        cacheKey(null)?.let { key ->
            biliSubtitleLyricsCache.get(key)?.let { return it }
        }
        // 等待请求时模组可能又改了名，查到的分 P 只能记在查它用的歌名下
        val played = songAsPlayed(song)
        val loaded = try {
            val subtitles = BiliSubtitleLyricsLoader.load(
                song = played,
                client = biliClient,
                preferredLanguage = options.preferredLanguage,
                aiSubtitleAllowed = options.aiSubtitleAllowed
            )
            val (lyrics, translatedLyrics) = alignSubtitleLyrics(subtitles.lyrics, subtitles.translatedLyrics)
            subtitles.copy(lyrics = lyrics, translatedLyrics = translatedLyrics)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.fallback("NERI-PlayerManager", "Bilibili CC 字幕歌词读取失败: id=${song.id}, song=${song.name}", error)
            LyricLoadFailure.note()
            BiliSubtitleLyrics()
        }
        withLyricsCacheWriteLock {
            if (lyricsCacheGeneration.get() != cacheGeneration) return@withLyricsCacheWriteLock
            val resolvedCid = loaded.cid
            if (resolvedCid != null) {
                played.biliPartLookupOrNull()?.let { lookup -> biliResolvedCidCache.put(lookup, resolvedCid) }
            }
            // 首选轨道失败时结果是后备轨道, 不做缓存, 下次仍然重试首选轨道
            if (loaded.preferredTrackMatched &&
                loaded.translationComplete &&
                (loaded.lyrics.isNotEmpty() || loaded.translatedLyrics.isNotEmpty())
            ) {
                cacheKey(loaded.cid)?.let { key -> biliSubtitleLyricsCache.put(key, loaded) }
            }
        }
        if (loaded.lyrics.isNotEmpty() || loaded.confirmedAbsent || !isBiliCcOriginal(song)) return loaded
        // 等待期间其他界面可能已经读到同一份字幕; 原文已被别的来源接管时不能再把它找回来
        return cacheKey(null)?.let(biliSubtitleLyricsCache::get)?.copy(reusedAfterFailure = true) ?: loaded
    }

    /** 正在放的那个分 P 有哪些字幕可选 */
    suspend fun loadBiliSubtitleTracks(song: SongItem, biliClient: BiliClient): BiliSubtitleTracks =
        BiliSubtitleLyricsLoader.loadTracks(songAsPlayed(song), biliClient)

    /** 记录当前歌曲的原文是否由 CC 字幕提供，供翻译行判断来源 */
    internal fun markBiliCcOriginal(song: SongItem, fromCc: Boolean) {
        val key = biliCcMarkerKey(song) ?: return
        if (fromCc) {
            biliCcOriginalSongs.put(key, true)
        } else {
            biliCcOriginalSongs.remove(key)
        }
    }

    internal fun isBiliCcOriginal(song: SongItem): Boolean {
        val key = biliCcMarkerKey(song) ?: return false
        if (biliCcOriginalSongs.get(key) != true) return false
        if (song.lyricSyncEdited == true) return false
        if (!song.matchedLyric.isNullOrBlank()) return false
        return !song.isLocalSong()
    }

    private fun biliCcMarkerKey(song: SongItem): String? {
        val avid = song.biliAvidOrNull() ?: return null
        return "$avid:${song.biliCidOrNull() ?: 0L}"
    }

    private fun isBiliSubtitleSource(song: SongItem, biliSourceTag: String): Boolean =
        song.channelId == "bilibili" || song.album.startsWith(biliSourceTag)

    private fun biliSubtitleLyricsCacheKey(song: SongItem, cid: Long?): String? {
        val avid = song.biliAvidOrNull() ?: return null
        val resolvedCid = cid
            ?: song.biliCidOrNull()
            ?: songAsPlayed(song).biliPartLookupOrNull()?.let { biliResolvedCidCache.get(it) }
            ?: return null
        return "$avid:$resolvedCid"
    }

    /** 模组在开播后才改显示的歌名，音频仍是按原名选的分 P，找字幕也要用原名 */
    private fun songAsPlayed(song: SongItem): SongItem = SongLabels.original(song)

    private fun preferredLyricSourceCacheKey(
        song: SongItem,
        preference: LyricSourcePreference,
        preferWordTimed: Boolean
    ): String = buildString {
        append(song.stableKey())
        append('|')
        append(song.name.trim())
        append('|')
        append(song.artist.trim())
        append('|')
        append(song.album.trim())
        append('|')
        append(song.durationMs)
        append('|')
        append(song.matchedLyricSource)
        append('|')
        append(song.matchedSongId)
        append('|')
        append(song.lyricSyncEdited == true && song.matchedRomanizedLyric != null)
        append('|')
        append(preference.storageValue)
        append('|')
        append(preferWordTimed)
    }

    internal fun peekPreferredLyricSourceResult(
        song: SongItem,
        preference: LyricSourcePreference,
        preferWordTimed: Boolean
    ): PreferredLyricSourceResult? {
        if (!shouldTryPreferredLyricSource(song, preference)) return null
        val cacheKey = preferredLyricSourceCacheKey(song, preference, preferWordTimed)
        return withLyricsCacheReadLock { preferredLyricSourceCache.get(cacheKey) }
    }

    /**
     * 非本地曲目先尝试用户指定的歌词源，失败后保留原有歌词回退路径
     */
    internal suspend fun tryGetPreferredLyricSourceResult(
        song: SongItem,
        preference: LyricSourcePreference,
        preferWordTimed: Boolean,
        editableLyricsMatcher: EditableLyricsMatcher,
        neteaseClient: NeteaseClient,
        neteaseLyricsCache: LruCache<Long, NeteaseLyricsCacheEntry>
    ): PreferredLyricSourceResult? {
        if (!shouldTryPreferredLyricSource(song, preference)) return null
        val cacheKey = preferredLyricSourceCacheKey(song, preference, preferWordTimed)
        peekPreferredLyricSourceResult(song, preference, preferWordTimed)?.let { return it }
        val cacheGeneration = currentLyricsCacheGeneration()
        val knownNeteaseId = resolveKnownNeteaseLyricSongId(song)
        if (preference == LyricSourcePreference.CloudMusic && knownNeteaseId != null) {
            // 网易云曲目按 ID 精确取词, 比文本搜索更准, 优先走这条路
            val matchedId = knownNeteaseId
            return getNeteaseLyrics(matchedId, neteaseClient, neteaseLyricsCache).takeIf {
                it.isNotEmpty()
            }?.let { entries ->
                PreferredLyricSourceResult(
                    lyrics = entries,
                    translatedLyrics = getNeteaseTranslatedLyrics(
                        matchedId, neteaseClient, neteaseLyricsCache
                    ),
                    romanizedLyrics = loadNeteaseRomanizedFallback(
                        song, preferWordTimed, editableLyricsMatcher, neteaseClient, neteaseLyricsCache,
                        matchedNeteaseSongId = matchedId
                    ),
                    source = preference
                )
            }?.also { result ->
                withLyricsCacheWriteLock {
                    if (lyricsCacheGeneration.get() == cacheGeneration) {
                        preferredLyricSourceCache.put(cacheKey, result)
                    }
                }
            }
        }
        val matchSource = preference.matchSource ?: return null
        val request = EditableLyricMatchRequest(
            keyword = listOf(song.name, song.artist)
                .filter { it.isNotBlank() }
                .joinToString(" "),
            trackName = song.name,
            artistName = song.artist,
            albumName = song.album,
            durationMs = song.durationMs,
            preferWordTimed = preferWordTimed,
            sources = setOf(matchSource)
        )
        val matches = try {
            editableLyricsMatcher.matchHighConfidenceLyricsForSource(request, matchSource)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback("NERI-PlayerManager", "默认歌词源匹配失败: source=$matchSource, id=${song.id}, song=${song.name}", error)
            LyricLoadFailure.note()
            emptyList()
        }
        val selected = selectFirstUsableAutomaticExternalLyrics(
            expectedDurationMs = song.durationMs,
            expectedTitle = song.name,
            expectedArtist = song.artist,
            matches = matches
        ) ?: run {
            NPLogger.d(
                "NERI-PlayerManager",
                "默认歌词源 " + preference.storageValue + " 未找到歌名、歌手和时长均匹配的歌词: " +
                    song.name + ", durationMs=" + song.durationMs + ", candidates=" + matches.size
            )
            return null
        }
        NPLogger.d(
            "NERI-PlayerManager",
            "默认歌词源 " + preference.storageValue + " 命中 '" + song.name +
                "', durationDeltaMs=" + selected.durationDeltaMs
        )
        return PreferredLyricSourceResult(
            lyrics = selected.lyrics,
            translatedLyrics = selected.translatedLyrics,
            romanizedLyrics = selected.romanizedLyrics.takeIf { it.isNotEmpty() }
                ?: loadNeteaseRomanizedFallback(song, preferWordTimed, editableLyricsMatcher, neteaseClient,
                    neteaseLyricsCache, matchedNeteaseSongId = selected.neteaseSongId),
            source = preference
        ).also { result ->
            withLyricsCacheWriteLock {
                if (lyricsCacheGeneration.get() == cacheGeneration) {
                    preferredLyricSourceCache.put(cacheKey, result)
                }
            }
        }
    }

    private suspend fun getYouTubeMusicLyrics(
        song: SongItem,
        youtubeMusicClient: YouTubeMusicClient,
        lrcLibClient: LrcLibLyricsRepository,
        editableLyricsMatcher: EditableLyricsMatcher,
        preferWordTimedLyrics: Boolean,
        ytMusicLyricsCache: LruCache<String, YouTubeMusicLyricsCacheEntry>,
        fallbackPlainLyrics: String?
    ): List<LyricEntry> {
        val cacheKey = buildYouTubeMusicLyricsCacheKey(song)
        val externalMatchCacheKey = buildYouTubeMusicExternalLyricMatchCacheKey(song)
        getUsableYouTubeMusicLyricsCacheEntry(cacheKey, ytMusicLyricsCache)?.let { cached ->
            if (
                cached.externalMatchCacheKey != null &&
                cached.externalMatchCacheKey != externalMatchCacheKey
            ) {
                ytMusicLyricsCache.remove(cacheKey)
            } else {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "Using cached YT Music lyrics for '" + song.name + "'"
                )
                return cached.lyrics
            }
        }

        val videoId = extractYouTubeMusicVideoId(song.mediaUri)
        return withContext(Dispatchers.IO) {
            try {
                val externalLyrics = loadDurationMatchedExternalLyrics(
                    song = song,
                    editableLyricsMatcher = editableLyricsMatcher,
                    preferWordTimedLyrics = preferWordTimedLyrics,
                    ytMusicLyricsCache = ytMusicLyricsCache,
                    cacheKey = cacheKey,
                    externalMatchCacheKey = externalMatchCacheKey
                )
                if (externalLyrics != null) {
                    ytMusicLyricsCache.put(
                        cacheKey,
                        YouTubeMusicLyricsCacheEntry(
                            lyrics = externalLyrics.lyrics,
                            translatedLyrics = externalLyrics.translatedLyrics,
                            translationLookupComplete = true,
                            externalMatchCacheKey = externalMatchCacheKey,
                            externalMatchSource = externalLyrics.source,
                            externalMatchDurationDeltaMs = externalLyrics.durationDeltaMs
                        )
                    )
                    return@withContext externalLyrics.lyrics
                }

                val lrcLibResult = try {
                    val durationSeconds = song.durationMs / 1_000L
                    lrcLibClient.getLyrics(
                        trackName = song.name,
                        artistName = song.artist,
                        durationSeconds = durationSeconds
                    ) ?: lrcLibClient.searchLyrics(
                        trackName = song.name,
                        artistName = song.artist,
                        durationSeconds = durationSeconds
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    NPLogger.fallback("NERI-PlayerManager", "LRCLIB lookup failed: id=${song.id}, song=${song.name}", error)
                    LyricLoadFailure.note()
                    null
                }

                val syncedLyrics = lrcLibResult?.syncedLyrics?.takeIf { it.isNotBlank() }
                if (syncedLyrics != null) {
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "Using LRCLIB synced lyrics for '" + song.name + "'"
                    )
                    val entries = parseSafeLyricEntries(
                        rawLyric = syncedLyrics,
                        durationMs = song.durationMs,
                        logPrefix = "LRCLIB 歌词解析失败"
                    ).orEmpty()
                    if (entries.isNotEmpty()) {
                        ytMusicLyricsCache.put(
                            cacheKey,
                            YouTubeMusicLyricsCacheEntry(
                                lyrics = entries,
                                translationLookupComplete = true,
                                externalMatchCacheKey = null
                            )
                        )
                        return@withContext entries
                    }
                }

                val plainLyrics = lrcLibResult?.plainLyrics?.takeIf { it.isNotBlank() }
                val recoveredPlainLyrics = plainLyrics?.takeIf {
                    lrcLibResult.plainLyricsRecoveredFromCollapsedTimeline
                }
                if (plainLyrics != null && recoveredPlainLyrics == null) {
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "Using LRCLIB plain lyrics for '" + song.name + "'"
                    )
                    val entries = convertPlainLyricsToEntries(
                        plainLyrics,
                        song.durationMs
                    )
                    if (entries.isNotEmpty()) {
                        ytMusicLyricsCache.put(
                            cacheKey,
                            YouTubeMusicLyricsCacheEntry(
                                lyrics = entries,
                                translationLookupComplete = true,
                                externalMatchCacheKey = null
                            )
                        )
                        return@withContext entries
                    }
                }

                if (!videoId.isNullOrBlank()) {
                    val youtubeLyrics = try {
                        youtubeMusicClient.getLyrics(videoId)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        NPLogger.d(
                            "NERI-PlayerManager",
                            "YouTube Music lyric lookup failed: " + error.message
                        )
                        LyricLoadFailure.note()
                        null
                    }
                    val lyricsText = youtubeLyrics?.lyrics.orEmpty()
                    if (lyricsText.isNotBlank()) {
                        NPLogger.d(
                            "NERI-PlayerManager",
                            "Using YouTube Music API lyrics for '" + song.name + "'"
                        )
                        val entries = parseMatchedExternalLyricEntries(
                            rawLyric = lyricsText,
                            durationMs = song.durationMs,
                            logPrefix = "YouTube Music 歌词解析失败"
                        )
                        if (entries.isNotEmpty()) {
                            ytMusicLyricsCache.put(
                                cacheKey,
                                YouTubeMusicLyricsCacheEntry(
                                    lyrics = entries,
                                    translationLookupComplete = true,
                                    externalMatchCacheKey = null
                                )
                            )
                            return@withContext entries
                        }
                    }
                }

                if (recoveredPlainLyrics != null) {
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "Using recovered LRCLIB plain lyrics for '" + song.name + "'"
                    )
                    val entries = convertPlainLyricsToEntries(
                        recoveredPlainLyrics,
                        song.durationMs
                    )
                    return@withContext entries
                }

                if (fallbackPlainLyrics != null) {
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "Using deferred YouTube plain lyrics for '" + song.name + "'"
                    )
                    return@withContext convertPlainLyricsToEntries(
                        fallbackPlainLyrics,
                        song.durationMs
                    )
                }
                emptyList()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.e("NERI-PlayerManager", "getYouTubeMusicLyrics failed: id=${song.id}, song=${song.name}", error)
                LyricLoadFailure.note()
                emptyList()
            }
        }
    }

    private suspend fun getYouTubeMusicTranslatedLyrics(
        song: SongItem,
        editableLyricsMatcher: EditableLyricsMatcher,
        ytMusicLyricsCache: LruCache<String, YouTubeMusicLyricsCacheEntry>
    ): List<LyricEntry> {
        val cacheKey = buildYouTubeMusicLyricsCacheKey(song)
        val cached = getUsableYouTubeMusicLyricsCacheEntry(cacheKey, ytMusicLyricsCache)
        if (cached != null) {
            val externalMatchCacheKey = buildYouTubeMusicExternalLyricMatchCacheKey(song)
            if (cached.externalMatchCacheKey == externalMatchCacheKey) {
                return cached.translatedLyrics
            }
            if (cached.externalMatchCacheKey != null) {
                ytMusicLyricsCache.remove(cacheKey)
            } else {
                val resolvedCacheEntry = resolveYouTubeMusicTranslationCacheEntry(
                    cached = cached,
                    externalLyrics = null
                )!!
                if (resolvedCacheEntry != cached) {
                    ytMusicLyricsCache.put(cacheKey, resolvedCacheEntry)
                }
                return resolvedCacheEntry.translatedLyrics
            }
        }

        val externalMatchCacheKey = buildYouTubeMusicExternalLyricMatchCacheKey(song)
        val externalLyrics = loadDurationMatchedExternalLyrics(
            song = song,
            editableLyricsMatcher = editableLyricsMatcher,
            // 翻译歌词链路与主歌词链路共用同一次外部匹配结果, 这里保持既有默认(偏好逐词),
            // 避免为了一个次要路径改动公开 API。
            preferWordTimedLyrics = true,
            ytMusicLyricsCache = ytMusicLyricsCache,
            cacheKey = cacheKey,
            externalMatchCacheKey = externalMatchCacheKey
        )
        val resolvedCacheEntry = resolveYouTubeMusicTranslationCacheEntry(
            cached = null,
            externalLyrics = externalLyrics
        ) ?: return emptyList()
        ytMusicLyricsCache.put(
            cacheKey,
            if (externalLyrics == null) {
                resolvedCacheEntry
            } else {
                resolvedCacheEntry.copy(
                    externalMatchCacheKey = externalMatchCacheKey,
                    externalMatchSource = externalLyrics.source,
                    externalMatchDurationDeltaMs = externalLyrics.durationDeltaMs
                )
            }
        )
        return resolvedCacheEntry.translatedLyrics
    }

    private suspend fun loadDurationMatchedExternalLyrics(
        song: SongItem,
        editableLyricsMatcher: EditableLyricsMatcher,
        preferWordTimedLyrics: Boolean,
        ytMusicLyricsCache: LruCache<String, YouTubeMusicLyricsCacheEntry>,
        cacheKey: String,
        externalMatchCacheKey: String
    ): DurationMatchedExternalLyrics? {
        if (song.durationMs <= 0L) {
            return null
        }
        getUsableYouTubeMusicLyricsCacheEntry(cacheKey, ytMusicLyricsCache)
            ?.let { cached ->
                val cachedMatch = resolveCachedYouTubeExternalLyricMatch(
                    cached = cached,
                    externalMatchCacheKey = externalMatchCacheKey
                ) ?: return@let
                NPLogger.d(
                    "NERI-PlayerManager",
                    "Using cached external lyrics match for '" + song.name + "'"
                )
                return cachedMatch
            }
        val request = EditableLyricMatchRequest(
            keyword = listOf(song.name, song.artist)
                .filter { it.isNotBlank() }
                .joinToString(" "),
            trackName = song.name,
            artistName = song.artist,
            albumName = song.album,
            durationMs = song.durationMs,
            preferWordTimed = preferWordTimedLyrics,
            sources = automaticYouTubeExternalLyricSources
        )
        val resolvedLyrics = loadFirstUsableAutomaticExternalLyrics(
            request = request,
            expectedDurationMs = song.durationMs,
            expectedTitle = song.name,
            expectedArtist = song.artist
        ) { source ->
            editableLyricsMatcher.matchHighConfidenceLyricsForSource(request, source)
        }
        resolvedLyrics?.let { matchedLyrics ->
            NPLogger.d(
                "NERI-PlayerManager",
                "Using " + matchedLyrics.source + " lyrics for '" + song.name +
                    "', durationDeltaMs=" + matchedLyrics.durationDeltaMs +
                    ", hasTranslation=" + matchedLyrics.translatedLyrics.isNotEmpty()
            )
        }
        return resolvedLyrics
    }

    internal suspend fun loadFirstUsableAutomaticExternalLyrics(
        request: EditableLyricMatchRequest,
        expectedDurationMs: Long,
        expectedTitle: String,
        expectedArtist: String,
        sourceLoader: suspend (EditableLyricMatchSource) -> List<RankedEditableLyricMatch>
    ): DurationMatchedExternalLyrics? {
        for (source in automaticYouTubeExternalLyricSourceOrder) {
            if (source !in request.sources) continue
            val selectedLyrics = selectFirstUsableAutomaticExternalLyrics(
                expectedDurationMs = expectedDurationMs,
                expectedTitle = expectedTitle,
                expectedArtist = expectedArtist,
                matches = sourceLoader(source)
            )
            if (selectedLyrics != null) {
                return selectedLyrics
            }
        }
        return null
    }

    internal fun resolveCachedYouTubeExternalLyricMatch(
        cached: YouTubeMusicLyricsCacheEntry,
        externalMatchCacheKey: String
    ): DurationMatchedExternalLyrics? {
        if (cached.externalMatchCacheKey != externalMatchCacheKey) {
            return null
        }
        val source = cached.externalMatchSource ?: return null
        return DurationMatchedExternalLyrics(
            lyrics = cached.lyrics,
            translatedLyrics = cached.translatedLyrics,
            source = source,
            durationDeltaMs = cached.externalMatchDurationDeltaMs
        )
    }

    internal fun selectDurationMatchedExternalLyrics(
        expectedDurationMs: Long,
        expectedTitle: String,
        expectedArtist: String,
        candidates: List<EditableLyricMatchCandidate>
    ): DurationMatchedExternalLyrics? {
        val matches = candidates.map { candidate ->
            RankedEditableLyricMatch(
                candidate = candidate,
                score = 0,
                durationDeltaMs = if (expectedDurationMs > 0L && candidate.durationMs > 0L) {
                    kotlin.math.abs(expectedDurationMs - candidate.durationMs)
                } else {
                    null
                },
                confidence = EditableLyricMatchConfidence.HIGH,
                hasWordTiming = hasEditableLyricWordTiming(candidate.lyrics)
            )
        }
        return selectRankedDurationMatchedExternalLyrics(
            expectedDurationMs = expectedDurationMs,
            expectedTitle = expectedTitle,
            expectedArtist = expectedArtist,
            matches = matches
        )
    }

    internal fun selectRankedDurationMatchedExternalLyrics(
        expectedDurationMs: Long,
        expectedTitle: String,
        expectedArtist: String,
        matches: List<RankedEditableLyricMatch>
    ): DurationMatchedExternalLyrics? {
        if (
            expectedDurationMs <= 0L ||
            expectedTitle.isBlank() ||
            expectedArtist.isBlank()
        ) {
            return null
        }
        return selectFirstUsableAutomaticExternalLyrics(
            expectedDurationMs = expectedDurationMs,
            expectedTitle = expectedTitle,
            expectedArtist = expectedArtist,
            matches = matches.sortedWith(automaticExternalLyricMatchComparator())
        )
    }

    internal fun selectFirstUsableAutomaticExternalLyrics(
        expectedDurationMs: Long,
        expectedTitle: String,
        expectedArtist: String,
        matches: List<RankedEditableLyricMatch>
    ): DurationMatchedExternalLyrics? {
        if (
            expectedDurationMs <= 0L ||
            expectedTitle.isBlank() ||
            expectedArtist.isBlank()
        ) {
            return null
        }
        for (match in matches) {
            if (match.confidence != EditableLyricMatchConfidence.HIGH) {
                continue
            }
            val candidate = match.candidate
            if (
                candidate.durationMs <= 0L ||
                !isExternalLyricDurationCompatible(expectedDurationMs, candidate.durationMs)
            ) {
                continue
            }
            if (!isReliableLyricMatchIdentity(
                    expectedTitle = expectedTitle,
                    expectedArtist = expectedArtist,
                    candidateTitle = candidate.title,
                    candidateArtist = candidate.artist
                )
            ) {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "Rejected duration-compatible lyrics with mismatched identity: " +
                        "expected='$expectedTitle' by '$expectedArtist', " +
                        "candidate='${candidate.title}' by '${candidate.artist}'"
                )
                continue
            }
            val entries = parseMatchedExternalLyricEntries(
                rawLyric = candidate.lyrics,
                durationMs = expectedDurationMs,
                logPrefix = candidate.source.name + " 歌词解析失败"
            )
            if (entries.isEmpty()) {
                continue
            }
            val translatedEntries = candidate.translatedLyrics
                ?.takeIf { it.isNotBlank() }
                ?.let { translatedLyrics ->
                    parseMatchedExternalLyricEntries(
                        rawLyric = translatedLyrics,
                        durationMs = expectedDurationMs,
                        logPrefix = candidate.source.name + " 翻译歌词解析失败"
                    )
                }
                .orEmpty()
            return DurationMatchedExternalLyrics(
                lyrics = entries,
                translatedLyrics = translatedEntries,
                source = candidate.source,
                durationDeltaMs = kotlin.math.abs(expectedDurationMs - candidate.durationMs),
                romanizedLyrics = parseEmbeddedPhoneticLyrics(candidate.lyrics),
                neteaseSongId = candidate.id.toLongOrNull()?.takeIf {
                    candidate.source == EditableLyricMatchSource.CLOUD_MUSIC && it > 0L
                }
            )
        }
        return null
    }
}

private val automaticYouTubeExternalLyricSourceOrder = listOf(
    EditableLyricMatchSource.KUGOU,
    EditableLyricMatchSource.CLOUD_MUSIC,
    EditableLyricMatchSource.QQ_MUSIC,
    EditableLyricMatchSource.LRCLIB
)

private val automaticYouTubeExternalLyricSources = automaticYouTubeExternalLyricSourceOrder.toSet()

private fun automaticExternalLyricMatchComparator(): Comparator<RankedEditableLyricMatch> {
    return compareByDescending<RankedEditableLyricMatch> {
        editableLyricMatchSourcePriority(it.candidate.source)
    }
        .thenByDescending { it.confidence.rank }
        .thenBy { it.durationDeltaMs ?: Long.MAX_VALUE }
        .thenByDescending { it.score }
        .thenBy { it.candidate.title }
}
