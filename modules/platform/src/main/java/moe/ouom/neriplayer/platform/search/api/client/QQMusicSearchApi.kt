package moe.ouom.neriplayer.platform.search.api.client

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
 * File: moe.ouom.neriplayer.platform.search.api.client/QQMusicSearchApi
 * Created: 2025/8/17
 */

import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.platform.search.api.NativeLyricSearchApi
import moe.ouom.neriplayer.platform.search.api.codec.decodeQQMusicLyricPayload
import moe.ouom.neriplayer.platform.search.api.codec.stripUntranslatedPlaceholderLines
import moe.ouom.neriplayer.data.model.qqmusic.search.QQMusicDetailResponse
import moe.ouom.neriplayer.data.model.qqmusic.search.QQMusicLyricContainer
import moe.ouom.neriplayer.data.model.qqmusic.search.QQMusicSongMetadata
import moe.ouom.neriplayer.data.model.qqmusic.search.QQMusicTrackInfo
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.music.SongDetails
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * 全部请求以 y.qq.com 网页身份发出；搜索先走 musicu，失败或为空时回退旧版 CGI
 */
class QQMusicSearchApi(
    private val client: OkHttpClient,
    private val debugLogging: Boolean = false,
    private val retryBackoffMs: Long = DEFAULT_RETRY_BACKOFF_MS
) : NativeLyricSearchApi {

    companion object {
        private const val TAG = "QQMusicSearchApi"
        private const val DEBUG_JSON_PREVIEW_MAX_CHARS = 512
        private const val SEARCH_PAGE_SIZE = 20
        private const val MAX_RETRIES = 2
        private const val DEFAULT_RETRY_BACKOFF_MS = 500L
        private const val MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        private const val LEGACY_SEARCH_URL = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp"
        private const val WEB_ORIGIN = "https://y.qq.com"
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun search(keyword: String, page: Int): List<SongSearchInfo> {
        val query = keyword.trim()
        if (query.isEmpty()) return emptyList()
        val pageNumber = page.coerceAtLeast(1)
        return withContext(Dispatchers.IO) {
            searchQQMusicWithFallback(
                backends = listOf(
                    { searchMusicu(query, pageNumber) },
                    { searchLegacy(query, pageNumber) }
                ),
                onBackendFailure = { index, error ->
                    NPLogger.w(TAG, "QQ search backend $index failed: ${error.javaClass.simpleName} ${error.message}", error)
                }
            )
        }
    }

    private suspend fun searchMusicu(query: String, page: Int): List<SongSearchInfo> {
        val param = JSONObject()
            .put("query", query)
            .put("search_type", 0)
            .put("num_per_page", SEARCH_PAGE_SIZE)
            .put("page_num", page)
        val url = musicuUrl("req", "music.search.SearchCgiService", "DoSearchForQQMusicMobile", param)
        return parseQQMusicuSearchSongs(parseQQMusicJson(executeText(url)))
    }

    private suspend fun searchLegacy(query: String, page: Int): List<SongSearchInfo> {
        val url = LEGACY_SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("n", SEARCH_PAGE_SIZE.toString())
            .addQueryParameter("p", page.toString())
            .addQueryParameter("w", query)
            .addQueryParameter("cr", "1")
            .addQueryParameter("g_tk", "5381")
            .build()
        return parseQQMusicLegacySearchSongs(parseQQMusicJson(executeText(url)))
    }

    override suspend fun getSongInfo(id: String): SongDetails = getNativeSongInfo(id)

    suspend fun getSongMetadata(id: String): QQMusicSongMetadata = withContext(Dispatchers.IO) {
        val song = fetchSongData(id)
        QQMusicSongMetadata(
            details = song.toSongDetails(lyric = null, translatedLyric = null),
            durationMs = song.interval.takeIf { it > 0L }?.times(1000L) ?: 0L
        )
    }

    override suspend fun getNativeSongInfo(id: String): SongDetails {
        return withContext(Dispatchers.IO) {
            val songData = fetchSongData(id)
            val (lyric, translatedLyric) = getNativeLyrics(id)
            songData.toSongDetails(
                lyric = lyric,
                translatedLyric = translatedLyric
            )
        }
    }

    private suspend fun fetchSongData(id: String): QQMusicTrackInfo {
        val url = musicuUrl(
            "songinfo",
            "music.pf_song_detail_svr",
            "get_song_detail_yqq",
            JSONObject().put("song_mid", id)
        )
        val responseJson = executeText(url)
        logDetailResponse(label = url.encodedPath, responseJson = responseJson)

        val songInfoJson = parseQQMusicJson(responseJson).optJSONObject("songinfo")?.toString()
            ?: throw IOException("响应中找不到 songinfo 字段")

        return json.decodeFromString<QQMusicDetailResponse>(songInfoJson).data?.trackInfo
            ?: throw IOException("找不到ID为 $id 的歌曲详情")
    }

    private fun QQMusicTrackInfo.toSongDetails(
        lyric: String?,
        translatedLyric: String?
    ): SongDetails {
        return SongDetails(
            id = mid,
            songName = name,
            singer = singer.joinToString("/") { it.name },
            album = album.name,
            coverUrl = "https://y.qq.com/music/photo_new/T002R800x800M000${album.mid}.jpg",
            lyric = lyric,
            translatedLyric = translatedLyric
        )
    }

    private fun logDetailResponse(label: String, responseJson: String) {
        val preview = responseJson
            .replace(Regex("\\s+"), " ")
            .take(DEBUG_JSON_PREVIEW_MAX_CHARS)
        if (debugLogging) {
            NPLogger.d(TAG, "获取歌曲详情响应: label=$label, length=${responseJson.length}, preview=$preview")
            return
        }
        NPLogger.d(TAG, "获取歌曲详情响应: labelHash=${label.hashCode()}, length=${responseJson.length}")
    }

    suspend fun getNativeLyrics(songMid: String): Pair<String?, String?> {
        return try {
            val url = musicuUrl(
                "req",
                "music.musichallSong.PlayLyricInfo",
                "GetPlayLyricInfo",
                JSONObject()
                    .put("songMID", songMid)
                    // 不显式点名要翻译, 接口只回一个空的 trans
                    .put("trans", 1)
                    .put("qrc", 0)
                    .put("crypt", 0)
            )

            val responseJson = parseQQMusicJson(executeText(url)).toString()
            val envelope = json.decodeFromString<QQMusicLyricContainer>(responseJson).req
            if (envelope == null || envelope.code != 0) {
                if (envelope != null) {
                    NPLogger.w(
                        TAG,
                        "QQ lyric request rejected: songMid=$songMid code=${envelope.code}"
                    )
                } else {
                    NPLogger.w(TAG, "QQ lyric response has no req envelope: songMid=$songMid")
                }
                Pair(null, null)
            } else {
                val lyricResponse = envelope.data

                val lyric = decodeQQMusicLyricPayload(lyricResponse?.lyric)

                val translatedLyric = stripUntranslatedPlaceholderLines(
                    decodeQQMusicLyricPayload(lyricResponse?.trans)
                )

                NPLogger.d(TAG, "QQ 音乐歌词: songMid=$songMid, lyric=${lyric != null}, translated=${translatedLyric != null}")
                Pair(lyric, translatedLyric)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.e(TAG, "获取QQ音乐歌词失败: songMid=$songMid", error)
            LyricLoadFailure.note(instead = Pair(null, null))
        }
    }

    private fun musicuUrl(key: String, module: String, method: String, param: JSONObject): HttpUrl =
        MUSICU_URL.toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("data", buildQQMusicuPayload(key, module, method, param))
            .build()

    /** 网络抖动与 5xx 退避重试；429、其他 4xx 与内容错误重试也不会变好 */
    @Throws(IOException::class)
    private suspend fun executeText(url: HttpUrl): String {
        var attempt = 0
        while (true) {
            try {
                return client.newCall(webRequest(url)).awaitResponse { response ->
                    if (!response.isSuccessful) throw QQMusicHttpException(response.code)
                    response.body.string()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                val retryable = error !is QQMusicHttpException || error.isRetryable
                if (!retryable || attempt >= MAX_RETRIES) throw error
                attempt += 1
                NPLogger.fallback(TAG, "QQ request retry $attempt/$MAX_RETRIES: path=${url.encodedPath}", error)
                delay(retryDelayMs(attempt))
            }
        }
    }

    private fun retryDelayMs(attempt: Int): Long {
        val base = retryBackoffMs * (1L shl (attempt - 1))
        return (base * (0.5 + Random.nextDouble())).toLong()
    }

    private fun webRequest(url: HttpUrl): Request = Request.Builder()
        .url(url)
        .header("User-Agent", WEB_USER_AGENT)
        .header("Referer", "$WEB_ORIGIN/")
        .header("Origin", WEB_ORIGIN)
        .header("Accept", "application/json, text/plain, */*")
        .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        .build()
}
