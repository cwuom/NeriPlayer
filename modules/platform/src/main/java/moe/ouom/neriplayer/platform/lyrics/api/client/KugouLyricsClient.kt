package moe.ouom.neriplayer.platform.lyrics.api.client

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.platform.lyrics.api.codec.decodeKugouKrcDownloadPayload
import moe.ouom.neriplayer.platform.lyrics.api.codec.decodeKugouLyricDownload
import moe.ouom.neriplayer.platform.lyrics.api.codec.isKugouSearchAnswer
import moe.ouom.neriplayer.platform.lyrics.api.codec.parseKugouLyricCandidates
import moe.ouom.neriplayer.platform.lyrics.api.codec.parseKugouSearchResults
import moe.ouom.neriplayer.data.model.lyrics.kugou.KugouLyricCandidate
import moe.ouom.neriplayer.data.model.lyrics.kugou.KugouLyricsPayload
import moe.ouom.neriplayer.data.model.lyrics.kugou.KugouSongSearchResult
import moe.ouom.neriplayer.common.logging.NPLogger
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException

class KugouLyricsClient(private val okHttpClient: OkHttpClient) {

    suspend fun searchSongs(keyword: String, limit: Int = SEARCH_LIMIT): List<KugouSongSearchResult> =
        withContext(Dispatchers.IO) {
            if (keyword.isBlank()) return@withContext emptyList()
            try {
                executeString(searchUrl(keyword, page = 1, limit.coerceIn(1, SEARCH_LIMIT)))
                    ?.let(::parseKugouSearchResults).orEmpty()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.fallback(TAG, "Kugou search failed: keyword=$keyword", error)
                LyricLoadFailure.note(instead = emptyList())
            }
        }

    /** 供用户翻看的搜索结果。与 [searchSongs] 不同，失败时抛出来，界面才能提示重试 */
    @Throws(IOException::class)
    suspend fun searchPage(keyword: String, page: Int): List<KugouSongSearchResult> = withContext(Dispatchers.IO) {
        val body = executeString(searchUrl(keyword, page, PAGE_SIZE)) ?: throw IOException("Kugou search is unavailable")
        try {
            if (!isKugouSearchAnswer(body)) throw IOException("Kugou search was refused")
            parseKugouSearchResults(body)
        } catch (error: JSONException) {
            throw IOException("Kugou search returned an unreadable answer", error)
        }
    }

    private fun searchUrl(keyword: String, page: Int, limit: Int): String =
        "http://mobilecdn.kugou.com/api/v3/search/song".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("keyword", keyword)
            .addQueryParameter("page", page.toString())
            .addQueryParameter("pagesize", limit.toString())
            .addQueryParameter("showtype", "1")
            .build().toString()

    suspend fun searchLyricCandidates(song: KugouSongSearchResult): List<KugouLyricCandidate> {
        val url = "https://lyrics.kugou.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1")
            .addQueryParameter("man", "yes")
            .addQueryParameter("client", "pc")
            .addQueryParameter("keyword", "${song.artist} - ${song.title}")
            .addQueryParameter("duration", song.durationMs.toString())
            .addQueryParameter("hash", song.hash)
            .build()
        val body = executeString(url.toString()) ?: return emptyList()
        return parseKugouLyricCandidates(body)
    }

    suspend fun downloadKrcLyric(candidate: KugouLyricCandidate): KugouLyricsPayload? {
        val url = "https://lyrics.kugou.com/download".toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1")
            .addQueryParameter("client", "mobi")
            .addQueryParameter("id", candidate.id)
            .addQueryParameter("accesskey", candidate.accessKey)
            .addQueryParameter("fmt", "krc")
            .addQueryParameter("charset", "utf8")
            .build()
        val body = executeString(url.toString()) ?: return null
        return decodeKugouKrcDownloadPayload(body)
    }

    suspend fun downloadLrcLyric(candidate: KugouLyricCandidate): KugouLyricsPayload? {
        val url = "https://lyrics.kugou.com/download".toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1")
            .addQueryParameter("client", "pc")
            .addQueryParameter("id", candidate.id)
            .addQueryParameter("accesskey", candidate.accessKey)
            .addQueryParameter("fmt", "lrc")
            .addQueryParameter("charset", "utf8")
            .build()
        val body = executeString(url.toString()) ?: return null
        return decodeKugouLyricDownload(body)?.let(::KugouLyricsPayload)
    }

    private suspend fun executeString(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        return okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                NPLogger.d(TAG, "Kugou request returned ${response.code} for ${request.url.host}")
                if (LyricLoadFailure.isUnanswered(response.code)) LyricLoadFailure.note(Unit)
                return null
            }
            response.body.string().takeIf { it.isNotBlank() }
        }
    }

    companion object {
        private const val TAG = "KugouLyricsClient"
        private const val SEARCH_LIMIT = 8
        private const val PAGE_SIZE = 30
        private const val USER_AGENT = "NeriPlayer/1.0 (https://github.com/cwuom/NeriPlayer)"
    }
}
