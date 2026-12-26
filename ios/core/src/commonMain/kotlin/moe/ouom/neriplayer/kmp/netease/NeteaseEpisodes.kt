package moe.ouom.neriplayer.kmp.netease

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string

/**
 * 从歌曲编号找到播客的节目编号，找法和安卓的 NeteasePodcastEpisodes 一致。
 *
 * 队列、历史和歌单里只有歌曲编号，评论却挂在节目编号下面，服务端没有直接换算的接口。
 * 列表里见过的都记着，没见过的先按标题搜，再去主播的节目单里找
 */
internal class NeteaseEpisodes(private val transport: NeteaseTransport, private val original: suspend (Song) -> Song = { it }) {
    /** 节目单的一页。[end] 是下一页从哪里开始 */
    class Page(val rows: List<JsonElement>, val end: Int, val hasMore: Boolean)

    /** 歌曲详情里的主播，[userId] 是 0 时是普通歌曲。[number] 是上传时的期数，不是每个主播都有 */
    private class Host(val userId: Long, val number: Int?)

    private val lock = Mutex()

    /** 歌曲编号 → 节目编号，普通歌曲记成 [ORDINARY_SONG]。刚用过的排在后面，记满时先丢前面的 */
    private val known = LinkedHashMap<Long, Long>()

    // 同一期可能从两个地方同时来问，排队以后第二个直接用第一个找到的
    private val lookups = Mutex()

    /** 每档播客的节目单翻到了哪里。很长的一次翻不完，下次接着翻，不重复要前面的 */
    private val nextOffsets = HashMap<String, Int>()

    /** 没有音频的一期也占一条，翻页要按服务器给的条数算 */
    suspend fun page(podcastId: String, limit: Int, offset: Int, oldestFirst: Boolean = false): Page {
        val root = transport.api(
            "/dj/program/byradio",
            mapOf("radioId" to podcastId, "limit" to limit.toString(), "offset" to offset.toString(), "asc" to oldestFirst.toString())
        ).requireNeteaseOk("episodes")
        val rows = root.required("programs")
        remember(rows)
        val end = offset + rows.size
        return Page(rows, end, hasMore = rows.isNotEmpty() && (root.bool("more") || end < (root.int("count") ?: 0)))
    }

    /** 不是播客的歌返回 null。说不准，或者是播客却找不到是哪一期时抛出异常 */
    suspend fun programId(song: Song): Long? {
        val songId = song.id.toLongOrNull() ?: throw notFound(song.id)
        // 已经知道的不用等别的查完
        val programId = recall(songId) ?: try {
            lookups.withLock { recall(songId) ?: find(songId, song) }
        } catch (error: NeriException) {
            // 只是没找到是哪一期，不能说成评论区关了
            throw if (error.kind == ErrorKind.UNAVAILABLE) NeriException(ErrorKind.NOT_FOUND, error.message.orEmpty(), error) else error
        }
        return programId.takeIf { it != ORDINARY_SONG }
    }

    private suspend fun find(songId: Long, song: Song): Long {
        val host = host(songId)
        // 翻页、点赞和回复都会再问一遍，普通歌曲也记下来
        if (host?.userId == ORDINARY_SONG) return ORDINARY_SONG.also { lock.withLock { put(songId, it) } }
        // 搜索出错时还能去节目单里找
        var failure: Exception? = null
        val found = try {
            // 用户改过的歌名只在本机显示，搜不到东西，也不该发出去
            searched(songId, original(song).title)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = error
            null
        }
        return found ?: host?.let { listed(songId, it, song.album.trim()) } ?: throw failure ?: notFound(song.id)
    }

    /** 详情里没有这首歌或者没写主播时为 null，这时说不准是不是播客 */
    private suspend fun host(songId: Long): Host? {
        val row = transport.songDetailRows(listOf(songId)).firstOrNull { it.long("id") == songId } ?: return null
        // 单集的专辑名像“[DJ节目]某某的DJ节目 第3108期”
        val number = row["al"].string("name").orEmpty().substringAfterLast("第", "").removeSuffix("期").toIntOrNull()
        return row.long("djId")?.let { Host(it, number) }
    }

    private suspend fun searched(songId: Long, title: String): Long? {
        if (title.isBlank()) return null
        val root = transport.api(
            "/search/voice/get", mapOf("keyword" to title, "scene" to "normal", "limit" to SEARCH_PAGE.toString(), "offset" to "0")
        ).requireNeteaseOk("episode search")
        remember(root["data"].list("resources").mapNotNull { it["baseInfo"] })
        return recall(songId)
    }

    /** 播客改过名就对不上了，这时主播的每一档都看一看 */
    private suspend fun listed(songId: Long, host: Host, podcastName: String): Long? {
        val podcasts = transport.api("/djradio/get/byuser", mapOf("userId" to host.userId.toString()))
            .requireNeteaseOk("podcasts of a host").required("djRadios").mapNotNull { it.toPodcast() }
        var pagesLeft = MAX_PROGRAM_PAGES
        for (podcast in podcasts.filter { it.title == podcastName }.ifEmpty { podcasts }) {
            pagesLeft = readPrograms(podcast, host.number, songId, pagesLeft)
            recall(songId)?.let { return it }
            if (pagesLeft == 0) break
        }
        return null
    }

    /** 在 [podcast] 的节目单里找，最多翻 [pages] 页，返回还剩几页 */
    private suspend fun readPrograms(podcast: CollectionRef, number: Int?, songId: Long, pages: Int): Int {
        var pagesLeft = pages
        // 很长的节目单先直接翻到这一期附近
        if (number != null && podcast.trackCount > LOOKUP_PAGE) {
            pagesLeft--
            page(podcast.id, LOOKUP_PAGE, (number - LOOKUP_ENTRIES_BEFORE).coerceAtLeast(0), oldestFirst = true)
        }
        while (recall(songId) == null && pagesLeft > 0) {
            pagesLeft--
            val page = page(podcast.id, LOOKUP_PAGE, nextOffsets[podcast.id] ?: 0)
            // 到头以后下次从最新的重新翻
            if (page.hasMore) nextOffsets[podcast.id] = page.end else nextOffsets.remove(podcast.id)
            if (!page.hasMore) break
        }
        return pagesLeft
    }

    private suspend fun remember(programs: List<JsonElement>) = lock.withLock {
        programs.forEach { program ->
            val id = program.long("id")?.takeIf { it > 0 }
            val songId = program.episodeSongId()
            if (id != null && songId != null) put(songId, id)
        }
    }

    private suspend fun recall(songId: Long): Long? = lock.withLock { known[songId]?.also { put(songId, it) } }

    private fun put(songId: Long, programId: Long) {
        known.remove(songId)
        known[songId] = programId
        if (known.size > MAX_REMEMBERED) known.remove(known.keys.first())
    }

    private fun notFound(songId: String) = NeriException(ErrorKind.NOT_FOUND, "no podcast episode for song $songId")

    private companion object {
        const val ORDINARY_SONG = 0L
        const val MAX_REMEMBERED = 4000
        const val SEARCH_PAGE = 30

        /** 节目单连着要五次左右就会被拒绝一阵子，一次查找不把它用光 */
        const val MAX_PROGRAM_PAGES = 4

        /** 一期的内容有十几 KB，一页不要太多 */
        const val LOOKUP_PAGE = 200

        /** 中间有删掉的，实际位置在期数前面一些，三千期的播客差不到一百 */
        const val LOOKUP_ENTRIES_BEFORE = 150
    }
}

/** 这一期的音频对应的歌曲编号，没有音频时为 null */
internal fun JsonElement?.episodeSongId(): Long? = this["mainSong"].long("id")?.takeIf { it > 0 } ?: long("mainTrackId")?.takeIf { it > 0 }

/** 该有的列表没了，是平台的回答变了样，不能当成没有内容 */
internal fun JsonElement?.required(key: String): List<JsonElement> =
    this[key] as? JsonArray ?: throw NeriException(ErrorKind.BAD_RESPONSE, "netease podcast answer has no $key")
