package moe.ouom.neriplayer.kmp.bilibili

import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderContent
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderContentKind
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderVideo
import moe.ouom.neriplayer.engine.bilibili.CreatorPages
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.SectionKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.kmp.netease.runCatchingApi

/** UP 主：搜索、投稿、合集和系列。翻页游标是下一页的页码 */
internal class BiliCreators(private val api: BiliApi) {
    suspend fun search(keyword: String, page: Int): SearchPage {
        val data = api.signed(
            "https://api.bilibili.com/x/web-interface/wbi/search/type",
            mapOf("search_type" to "bili_user", "keyword" to keyword, "page" to (page + 1).toString())
        )
        val found = data.list("result").filter { it.string("type") == "bili_user" }.mapNotNull { item ->
            CollectionRef(
                Platform.BILIBILI, CollectionKind.ARTIST, item.long("mid")?.takeIf { it > 0 }?.toString() ?: return@mapNotNull null,
                title = plainText(item.string("uname")).ifEmpty { return@mapNotNull null },
                subtitle = plainText(item.string("usign")), coverUrl = httpsUrl(item.string("upic"))
            )
        }
        return SearchPage(collections = found, hasMore = page + 1 < (data.int("numPages") ?: 1))
    }

    /** 三个接口挨个取，同时发容易触发 412 风控 */
    suspend fun detail(ref: CollectionRef): CollectionDetail {
        val profile = runCatchingApi { api.get("https://api.bilibili.com/x/web-interface/card?mid=${ref.mid}").requireBiliOk("card")["data"] }
        val card = profile["card"]
        val videos = videos(ref, 1)
        val contents = runCatchingApi { contents(ref, 1) }
        val shown = ref.copy(
            title = card.string("name")?.ifBlank { null } ?: ref.title.ifBlank { videos.songs.firstOrNull()?.artist.orEmpty() },
            coverUrl = httpsUrl(card.string("face")) ?: ref.coverUrl, subtitle = ""
        )
        return CollectionDetail(
            shown, plainText(card.string("sign")), videos.songs, next = videos.cursor, followers = profile.long("follower") ?: 0,
            sections = listOfNotNull(
                contents?.takeIf { it.collections.isNotEmpty() }?.let { page ->
                    DetailSection(SectionKind.SEASONS, page.collections, more = shown.copy(kind = CollectionKind.CREATOR_ITEMS).takeIf { page.hasMore })
                }
            )
        )
    }

    suspend fun videos(ref: CollectionRef, page: Int): SearchPage {
        val data = space("arc/search", ref, mapOf("pn" to page.toString(), "ps" to VIDEOS.toString(), "order" to "pubdate"))
        val result = CreatorPages.videos(data.toString(), ref.mid, page, VIDEOS)
        return SearchPage(result.items.map { it.toSong() }, hasMore = result.hasMore, cursor = next(page, result.hasMore))
    }

    suspend fun contents(ref: CollectionRef, page: Int): SearchPage {
        val data = api.signed(
            "https://api.bilibili.com/x/polymer/web-space/seasons_series_list",
            mapOf("mid" to ref.id, "page_num" to page.toString(), "page_size" to CONTENTS.toString(), "web_location" to "333.999")
        )
        val result = CreatorPages.contents(data.toString(), ref.mid, page, CONTENTS)
        return SearchPage(
            collections = (result.collections + result.series).filter { it.total > 0 }.map { it.toRef(ref.title) },
            hasMore = result.hasMore, cursor = next(page, result.hasMore)
        )
    }

    private fun next(page: Int, hasMore: Boolean): String? = (page + 1).toString().takeIf { hasMore }

    private suspend fun space(path: String, ref: CollectionRef, params: Map<String, String>): JsonElement =
        api.signed("https://api.bilibili.com/x/space/wbi/$path", mapOf("mid" to ref.id) + params)
            ?: throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili space $path is empty")

    private val CollectionRef.mid: Long get() = id.toLongOrNull() ?: throw NeriException(ErrorKind.UNAVAILABLE, "bad uploader id")

    private fun UploaderVideo.toSong() = Song(
        platform = Platform.BILIBILI, id = bvid, title = title, artist = uploaderName,
        artists = listOf(ArtistRef(uploaderMid.toString(), uploaderName)), durationMs = durationSec * 1000L, coverUrl = coverUrl.ifBlank { null }
    )

    private fun UploaderContent.toRef(owner: String) = CollectionRef(
        Platform.BILIBILI, if (kind == UploaderContentKind.COLLECTION) CollectionKind.SEASON else CollectionKind.SERIES, id.toString(),
        title = title, subtitle = owner, coverUrl = coverUrl.ifBlank { null }, trackCount = total, ownerId = mid.toString()
    )

    private companion object {
        const val VIDEOS = 30
        const val CONTENTS = 20
    }
}
