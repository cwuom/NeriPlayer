package moe.ouom.neriplayer.kmp.bilibili

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliSponsorBlockSegment
import moe.ouom.neriplayer.kmp.crypto.Sha256
import moe.ouom.neriplayer.kmp.crypto.toHex
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.asText
import moe.ouom.neriplayer.kmp.net.items
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.string

/** 网友标注的片段，和安卓用同一个公开服务。只发视频编号哈希的前四位，服务器不知道在看哪个视频 */
internal class SponsorBlock(private val http: HttpTransport) {
    suspend fun segments(stream: ResolvedStream, durationMs: Long): List<BiliSponsorBlockSegment> {
        val bvid = stream.videoId?.takeIf(VIDEO_ID::matches) ?: return emptyList()
        val prefix = Sha256.digest(bvid.encodeToByteArray()).toHex().take(4)
        val response = http.execute(
            HttpRequest(
                "https://bsbsb.top/api/skipSegments/$prefix",
                headers = mapOf("Origin" to "https://github.com/cwuom/NeriPlayer", "User-Agent" to "NeriPlayer iOS"),
                timeoutSeconds = 3
            )
        )
        return if (response.isSuccessful) parse(response.text(), bvid, stream.videoPart, durationMs) else emptyList()
    }

    companion object {
        private val VIDEO_ID = Regex("^BV[0-9A-Za-z]{10}$")
        private val SKIPPED = setOf("sponsor", "intro", "outro", "music_offtopic", "filler", "padding")
        private const val DURATION_TOLERANCE_MS = 2_000L

        fun parse(body: String, bvid: String, part: Long, durationMs: Long): List<BiliSponsorBlockSegment> {
            val videos = runCatching { LenientJson.parseToJsonElement(body) }.getOrNull().items()
            return videos.filter { it.string("videoID") == bvid }.flatMap { it.list("segments") }
                .mapNotNull { it.toSegment(part, durationMs) }
                .sortedWith(compareBy({ it.startMs }, { it.endMs }, { it.uuid }))
        }

        private fun JsonElement.toSegment(part: Long, durationMs: Long): BiliSponsorBlockSegment? {
            if (this !is JsonObject || string("cid")?.toLongOrNull() != part || string("actionType") != "skip") return null
            val category = string("category")?.lowercase()?.takeIf { it in SKIPPED } ?: return null
            // 视频被替换过的话总长对不上，标注的位置也就不准了
            val marked = ((string("videoDuration")?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
            if (durationMs > 0 && marked > 0 && kotlin.math.abs(marked - durationMs) > DURATION_TOLERANCE_MS) return null
            val range = list("segment").map { it.asText()?.toDoubleOrNull() ?: return null }
            if (range.size != 2 || range.any { !it.isFinite() || it < 0 }) return null
            val start = (range[0] * 1000).toLong()
            val end = (range[1] * 1000).toLong().let { if (durationMs > 0) minOf(it, durationMs) else it }
            if (end <= start) return null
            return BiliSponsorBlockSegment(string("UUID") ?: return null, category, start, end)
        }
    }
}
