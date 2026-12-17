package moe.ouom.neriplayer.platform.youtube.api.parser

import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResult
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResultType
import org.json.JSONArray
import org.json.JSONObject

private const val TOPIC_CHANNEL_SUFFIX = " - Topic"

/** 解析 www.youtube.com 的视频搜索结果, 与 YouTube Music 的列表结构完全不同 */
internal object YouTubeWebSearchParser {
    fun parseVideos(root: JSONObject): List<YouTubeMusicSearchResult> = sections(root)
        .flatMap { it.optJSONObject("itemSectionRenderer")?.optJSONArray("contents").objects() }
        .mapNotNull { it.optJSONObject("videoRenderer") }
        .mapNotNull(::parseVideo)
        .distinctBy { it.videoId }
        .toList()

    fun continuation(root: JSONObject): String? = sections(root)
        .mapNotNull { it.optJSONObject("continuationItemRenderer") }
        .mapNotNull { it.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand") }
        .map { it.optString("token") }
        .firstOrNull(String::isNotBlank)

    private fun sections(root: JSONObject): Sequence<JSONObject> {
        val firstPage = root.optJSONObject("contents")
            ?.optJSONObject("twoColumnSearchResultsRenderer")
            ?.optJSONObject("primaryContents")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")
        val appended = root.optJSONArray("onResponseReceivedCommands").objects()
            .flatMap { it.optJSONObject("appendContinuationItemsAction")?.optJSONArray("continuationItems").objects() }
        return firstPage.objects() + appended
    }

    private fun parseVideo(renderer: JSONObject): YouTubeMusicSearchResult? {
        val videoId = renderer.optString("videoId")
        val title = text(renderer.optJSONObject("title"))
        // 直播没有时长, 不能当歌曲播放
        val durationText = text(renderer.optJSONObject("lengthText"))
        if (videoId.isBlank() || title.isBlank() || durationText.isBlank()) return null
        val artist = text(renderer.optJSONObject("ownerText") ?: renderer.optJSONObject("longBylineText"))
            .removeSuffix(TOPIC_CHANNEL_SUFFIX)
        return YouTubeMusicSearchResult(
            contentLabel = YouTubeContentLabel.from(explicit = false, musicVideo = true),
            videoId = videoId,
            title = title,
            artist = artist,
            album = "",
            subtitle = artist,
            coverUrl = coverUrl(renderer),
            durationText = durationText,
            durationMs = YouTubeMusicParser.parseDurationTextToMs(durationText),
            type = YouTubeMusicSearchResultType.Video
        )
    }

    private fun coverUrl(renderer: JSONObject): String =
        renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails").objects()
            .lastOrNull()?.optString("url").orEmpty()

    private fun text(node: JSONObject?): String {
        if (node == null) return ""
        return node.optString("simpleText").ifBlank {
            node.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
        }.trim()
    }

    private fun JSONArray?.objects(): Sequence<JSONObject> =
        this?.let { items -> (0 until items.length()).asSequence().mapNotNull(items::optJSONObject) }.orEmpty()
}
