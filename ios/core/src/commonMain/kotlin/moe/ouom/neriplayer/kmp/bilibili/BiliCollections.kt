package moe.ouom.neriplayer.kmp.bilibili

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.appendQuery
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string

/** 自己建的收藏夹之外的几种列表：别人的收藏夹、合集、系列和稍后再看 */
internal class BiliCollections(private val api: BiliApi) {
    /** 收藏的合集和别人的收藏夹。[isWhole] 时失效的不算，没能读完就抛出 */
    suspend fun collected(mid: Long, isWhole: Boolean = false): List<CollectionRef> {
        val found = ArrayList<CollectionRef>()
        var page = 1
        while (page <= MAX_PAGES) {
            val data = api.get(
                appendQuery(
                    "https://api.bilibili.com/x/v3/fav/folder/collected/list",
                    mapOf("up_mid" to mid.toString(), "pn" to page.toString(), "ps" to FOLDER_PAGE.toString(), "platform" to "web")
                )
            ).requireBiliOk("collected folders")["data"]
            val folders = data.list("list")
            folders.filter { !isWhole || (it.int("state") ?: 0) == 0 }.mapNotNullTo(found) { it.toCollected() }
            if (page * FOLDER_PAGE >= (data.int("count") ?: 0)) break
            if (isWhole && (folders.isEmpty() || page == MAX_PAGES)) throw incomplete()
            if (folders.isEmpty()) break
            page++
            delay(BiliApi.PAGE_GAP_MS)
        }
        return found.distinctBy { it.key }
    }

    private fun JsonElement.toCollected(): CollectionRef? {
        val seasonId = long("season_id") ?: long("series_id") ?: 0L
        val isSeason = (int("type") ?: if (seasonId > 0) SEASON_TYPE else 0) == SEASON_TYPE
        return CollectionRef(
            platform = Platform.BILIBILI,
            kind = if (isSeason) CollectionKind.SEASON else CollectionKind.FAVORITE_FOLDER,
            id = (long("id") ?: seasonId).takeIf { it > 0 }?.toString() ?: return null,
            title = string("title") ?: return null,
            subtitle = this["upper"].string("name").orEmpty(),
            coverUrl = httpsUrl(string("cover")),
            trackCount = int("media_count") ?: 0,
            ownerId = (long("mid")?.takeIf { it > 0 } ?: this["upper"].long("mid") ?: 0L).toString()
        )
    }

    /** [isWhole] 时没能读完就抛出 */
    suspend fun detail(ref: CollectionRef, isWhole: Boolean = false): CollectionDetail = when (ref.kind) {
        CollectionKind.SEASON -> season(ref, isWhole)
        CollectionKind.SERIES -> series(ref)
        else -> watchLater(ref, isWhole)
    }

    private suspend fun season(ref: CollectionRef, isWhole: Boolean): CollectionDetail {
        var info: JsonElement? = null
        val songs = pages(isWhole) { page ->
            val data = api.signed(
                "https://api.bilibili.com/x/polymer/web-space/seasons_archives_list",
                mapOf(
                    "mid" to ref.ownerId, "season_id" to ref.id, "sort_reverse" to "false",
                    "page_num" to page.toString(), "page_size" to ARCHIVE_PAGE.toString(), "web_location" to "333.999"
                )
            )
            info = info ?: data["meta"]
            val rows = data.list("archives")
            Page(rows.mapNotNull { it.toArchive(ref) }, rows.size, page * ARCHIVE_PAGE < (data["page"].int("total") ?: 0))
        }
        return CollectionDetail(
            ref.copy(
                title = info.string("name") ?: ref.title,
                coverUrl = ref.coverUrl ?: httpsUrl(info.string("cover")) ?: songs.firstOrNull()?.coverUrl,
                trackCount = songs.size
            ),
            description = info.string("description").orEmpty(), songs = songs
        )
    }

    private suspend fun series(ref: CollectionRef): CollectionDetail {
        val songs = pages { page ->
            val data = api.get(
                appendQuery(
                    "https://api.bilibili.com/x/series/archives",
                    mapOf(
                        "mid" to ref.ownerId, "series_id" to ref.id, "only_normal" to "true", "sort" to "desc",
                        "pn" to page.toString(), "ps" to ARCHIVE_PAGE.toString()
                    )
                )
            ).requireBiliOk("series")["data"]
            val rows = data.list("archives")
            Page(rows.mapNotNull { it.toArchive(ref) }, rows.size, page * ARCHIVE_PAGE < (data["page"].int("total") ?: 0))
        }
        return CollectionDetail(ref.copy(coverUrl = ref.coverUrl ?: songs.firstOrNull()?.coverUrl, trackCount = songs.size), songs = songs)
    }

    private suspend fun watchLater(ref: CollectionRef, isWhole: Boolean): CollectionDetail {
        val songs = pages(isWhole) { page ->
            val data = api.signed(
                "https://api.bilibili.com/x/v2/history/toview/web",
                mapOf(
                    "pn" to page.toString(), "ps" to WATCH_LATER_PAGE.toString(), "viewed" to "0", "key" to "",
                    "asc" to "false", "need_split" to "true", "web_location" to "333.881"
                )
            )
            // 番剧和课程没有可以单独取的音轨
            val rows = data.list("list")
            val videos = rows.filterNot { it.bool("is_pgc") || it.bool("is_pugv") }
            Page(videos.mapNotNull { it.toArchive(ref) }, rows.size, page * WATCH_LATER_PAGE < (data.int("count") ?: 0))
        }
        return CollectionDetail(ref.copy(coverUrl = songs.firstOrNull()?.coverUrl, trackCount = songs.size), songs = songs)
    }

    private fun JsonElement.toArchive(ref: CollectionRef): Song? {
        val owner = this["owner"]
        val name = owner.string("name") ?: ref.subtitle
        return Song(
            platform = Platform.BILIBILI,
            id = string("bvid") ?: long("aid")?.takeIf { it > 0 }?.let(BiliVideoId::fromAid) ?: return null,
            title = plainText(string("title")).ifEmpty { return null },
            artist = name,
            artists = listOf(ArtistRef(owner.long("mid")?.toString() ?: ref.ownerId, name)),
            durationMs = (long("duration") ?: 0L) * 1000L,
            coverUrl = httpsUrl(string("pic"))
        )
    }

    /** [rows] 是平台给了几条，取不了音轨的也算 */
    private class Page(val songs: List<Song>, val rows: Int, val hasMore: Boolean)

    /** 连续翻页太快会触发 412 风控，每页之间停一下 */
    private suspend fun pages(isWhole: Boolean = false, load: suspend (Int) -> Page): List<Song> {
        val songs = ArrayList<Song>()
        for (number in 1..MAX_PAGES) {
            if (number > 1) delay(BiliApi.PAGE_GAP_MS)
            val page = load(number)
            songs += page.songs
            if (!page.hasMore) break
            if (isWhole && number == MAX_PAGES) throw incomplete()
            // 整页都是取不了音轨的内容时，后面还可能有
            if (!isWhole && page.rows == 0) break
        }
        return songs.distinctBy { it.key }
    }

    private fun incomplete() = NeriException(ErrorKind.BAD_RESPONSE, "bilibili did not send every page")

    private companion object {
        const val SEASON_TYPE = 21
        const val FOLDER_PAGE = 20
        const val ARCHIVE_PAGE = 100
        const val WATCH_LATER_PAGE = 20
        const val MAX_PAGES = 60
    }
}
