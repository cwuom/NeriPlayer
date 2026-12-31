package moe.ouom.neriplayer.platform.netease.podcast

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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.netease.podcast/NeteasePodcastRequests
 * Created: 2026/12/25
 */

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.mapping.NeteasePodcastHost
import moe.ouom.neriplayer.platform.netease.mapping.NeteasePodcastMapping

private const val TAG = "NeteasePodcastEpisodes"
private const val MAX_REMEMBERED = 4000
private const val NOT_FOUND_CODE = 404

/** 普通歌曲的主播 id 是 0，记在表里时节目 id 也用 0 */
private const val ORDINARY_SONG = 0L

/** 节目单连着要五次左右就会被拒绝一阵子，一次查找不把它用光 */
private const val MAX_PROGRAM_PAGES = 4

/** 服务端一页最多给 500 期，但是一期的响应有十几 KB，再多会超过客户端的响应大小上限 */
private const val LOOKUP_PAGE_SIZE = 200

/** 中间有删掉的，实际位置在期数前面一些，三千期的播客差不到一百。期数落在一页里靠后的地方，前面多留一些 */
private const val LOOKUP_ENTRIES_BEFORE = 150

/**
 * 从歌曲 id 找到播客的节目 id。
 *
 * 队列、历史和下载里只有歌曲 id，评论却挂在节目 id 下面，服务端没有直接换算的接口。
 * 列表里见过的都记着，没见过的先按标题搜，再去主播的节目单里找
 */
internal class NeteasePodcastEpisodes(private val requests: NeteasePodcastRequests) {
    private val programIds = object : LinkedHashMap<Long, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?): Boolean = size > MAX_REMEMBERED
    }

    /** 每档播客的节目单翻到了哪里。很长的一次翻不完，下次接着翻，不重复要前面的 */
    private val nextOffsets = mutableMapOf<Long, Int>()

    // 同一期可能从两个地方同时来问，排队以后第二个直接用第一个找到的
    private val lookups = Mutex()

    fun remember(programs: List<NeteasePodcastProgram>) = synchronized(programIds) {
        programs.forEach { programIds[it.songId] = it.id }
    }

    /** 不是播客的歌返回 null，说不准或者是播客却找不到节目时抛出 404 */
    suspend fun programId(songId: Long, title: String, podcastName: String): Long? {
        // 已经知道的不用等别的查完
        val programId = known(songId) ?: lookups.withLock { known(songId) ?: find(songId, title, podcastName) }
        return programId.takeIf { it != ORDINARY_SONG }
    }

    private suspend fun find(songId: Long, title: String, podcastName: String): Long {
        val host = NeteasePodcastMapping.songHost(requests.songDetail(songId), songId)
        // 翻页、点赞和回复都会再问一遍，同名专辑里的普通歌曲也记下来
        if (host?.userId == ORDINARY_SONG) return ORDINARY_SONG.also { synchronized(programIds) { programIds[songId] = it } }
        val search = runCatchingNonCancellation { searched(songId, title) }
            .logFailure(TAG) { "search the episode of song $songId failed" }
        return search.getOrNull()
            ?: host?.let { listed(songId, it, podcastName) }
            ?: throw search.exceptionOrNull() ?: NeteaseApiException(NOT_FOUND_CODE, "no podcast episode for song $songId")
    }

    private fun known(songId: Long): Long? = synchronized(programIds) { programIds[songId] }

    private suspend fun searched(songId: Long, title: String): Long? {
        if (title.isBlank()) return null
        remember(NeteasePodcastMapping.searchedPrograms(requests.searchPrograms(title, NETEASE_PODCAST_FOUND_PAGE_SIZE, offset = 0)).items)
        return known(songId)
    }

    /** 播客改过名就对不上了，这时主播的每一档都看一看 */
    private suspend fun listed(songId: Long, host: NeteasePodcastHost, podcastName: String): Long? {
        currentCoroutineContext().ensureActive()
        val podcasts = NeteasePodcastMapping.radios(requests.hostRadios(host.userId)).items
        var pagesLeft = MAX_PROGRAM_PAGES
        for (podcast in podcasts.filter { it.name == podcastName }.ifEmpty { podcasts }) {
            pagesLeft = readPrograms(podcast, host.episodeNumber, songId, pagesLeft)
            known(songId)?.let { return it }
            if (pagesLeft == 0) break
        }
        return null
    }

    /** 在 [podcast] 的节目单里找，最多翻 [pages] 页，返回还剩几页 */
    private suspend fun readPrograms(podcast: NeteasePodcastRadio, episodeNumber: Int?, songId: Long, pages: Int): Int {
        var pagesLeft = pages
        // 很长的节目单先直接翻到这一期附近
        if (episodeNumber != null && podcast.programCount > LOOKUP_PAGE_SIZE) {
            pagesLeft--
            readPage(podcast.id, (episodeNumber - LOOKUP_ENTRIES_BEFORE).coerceAtLeast(0), oldestFirst = true)
        }
        while (known(songId) == null && pagesLeft > 0) {
            pagesLeft--
            val offset = nextOffsets[podcast.id] ?: 0
            val hasMore = readPage(podcast.id, offset, oldestFirst = false)
            if (hasMore) nextOffsets[podcast.id] = offset + LOOKUP_PAGE_SIZE else nextOffsets.remove(podcast.id)
            // 到头以后下次从最新的重新翻
            if (!hasMore) break
        }
        return pagesLeft
    }

    private suspend fun readPage(podcastId: Long, offset: Int, oldestFirst: Boolean): Boolean {
        currentCoroutineContext().ensureActive()
        val page = NeteasePodcastMapping.programs(requests.programs(podcastId, LOOKUP_PAGE_SIZE, offset, oldestFirst), offset)
        remember(page.items)
        return page.hasMore
    }
}
