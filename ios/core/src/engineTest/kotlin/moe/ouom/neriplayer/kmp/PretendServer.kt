package moe.ouom.neriplayer.kmp

import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** 账号编号要是真的 UUID，写进同步数据时会检查 */
internal const val HOME = "7f9c24e8-3b1a-4c6d-9e2f-5a8b7c6d1e0f"

/** 一台记得住改动的音乐服务器。列表和写入走两套网络代码，答的是同一份内容 */
internal class PretendServer {
    class Playlist(val id: String, var name: String, val owner: String, var isPublic: Boolean = false, val songs: MutableList<String> = mutableListOf())

    val account = ServerAccount(HOME, "家", "https://music.example.com", "neri", "secret")
    val calls = mutableListOf<Pair<String, HttpUrl>>()
    val starred = linkedSetOf<String>()
    val starredAlbums = linkedSetOf<String>()
    val ratings = mutableMapOf<String, Int>()
    val playlists = mutableListOf(Playlist("p1", "通勤", "neri", songs = mutableListOf("s1", "s2")), Playlist("p2", "别人的", "other"))
    val songIds = (1..150).mapTo(linkedSetOf()) { "s$it" }

    /** 收到这个请求时改答这一段，用来装出错和少见的回答；`error:50` 是服务器拒绝，`http:501` 是请求本身失败 */
    val answers = mutableMapOf<String, (HttpUrl) -> String>()

    val http = FakeHttp { request: HttpRequest -> answer(request.url.toHttpUrl()) }
    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = answer(request.url)
        val code = if (body.startsWith("http:")) body.removePrefix("http:").toInt() else 200
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
    }.build()

    fun count(method: String): Int = calls.count { it.first == method }
    fun last(method: String): HttpUrl = calls.last { it.first == method }.second

    private fun answer(url: HttpUrl): String {
        val method = url.encodedPath.substringAfterLast('/').removeSuffix(".view")
        calls += method to url
        val body = answers[method]?.invoke(url) ?: content(method, url)
        if (body.startsWith("http:")) return body
        if (body.startsWith("error:")) {
            return """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":${body.removePrefix("error:")},"message":"不行"}}}"""
        }
        return """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","openSubsonic":true${if (body.isEmpty()) "" else ",$body"}}}"""
    }

    private fun content(method: String, url: HttpUrl): String {
        val id = url.queryParameter("id")
        return when (method) {
            "getStarred2" -> """"starred2":{"song":[${starred.joinToString(",", transform = ::song)}],"album":[${starredAlbums.joinToString(",") { """{"id":"$it","name":"专辑$it","artist":"某人"}""" }}],"artist":[]}"""
            "getSong" -> if (id in songIds) """"song":${song(id!!)}""" else "error:70"
            "star", "unstar" -> {
                val songs = url.queryParameterValues("id").filterNotNull()
                val albums = url.queryParameterValues("albumId").filterNotNull()
                if (method == "star") { starred += songs; starredAlbums += albums } else { starred -= songs.toSet(); starredAlbums -= albums.toSet() }
                ""
            }
            "setRating" -> "".also { ratings[id!!] = url.queryParameter("rating")!!.toInt() }
            "getOpenSubsonicExtensions" -> """"openSubsonicExtensions":[{"name":"songLyrics","versions":[1,2]}]"""
            "getPlaylists" -> """"playlists":{"playlist":[${playlists.joinToString(",") { head(it) + "}" }}]}"""
            "getPlaylist" -> """"playlist":${full(playlists.single { it.id == id })}"""
            "createPlaylist" -> Playlist("p${playlists.size + 1}", url.queryParameter("name")!!, "neri", songs = url.queryParameterValues("songId").filterNotNull().toMutableList())
                .also { playlists += it }.let { """"playlist":${full(it)}""" }
            "updatePlaylist" -> "".also { update(playlists.single { it.id == url.queryParameter("playlistId") }, url) }
            "deletePlaylist" -> "".also { playlists.removeAll { it.id == id } }
            else -> ""
        }
    }

    private fun update(playlist: Playlist, url: HttpUrl) {
        url.queryParameter("name")?.let { playlist.name = it }
        url.queryParameter("public")?.let { playlist.isPublic = it == "true" }
        playlist.songs += url.queryParameterValues("songIdToAdd").filterNotNull()
        url.queryParameterValues("songIndexToRemove").mapNotNull { it?.toInt() }.sortedDescending().forEach { playlist.songs.removeAt(it) }
    }

    fun song(id: String): String =
        """{"id":"$id","title":"歌$id","artist":"某人","artistId":"a1","album":"某专辑","albumId":"al1","duration":200,"coverArt":"c1"${if (id in starred) ""","starred":"2026-12-24T00:00:00Z"""" else ""},"userRating":${ratings[id] ?: 0}}"""

    private fun head(playlist: Playlist): String =
        """{"id":"${playlist.id}","name":"${playlist.name}","owner":"${playlist.owner}","public":${playlist.isPublic},"songCount":${playlist.songs.size}"""

    private fun full(playlist: Playlist): String = head(playlist) + ""","entry":[${playlist.songs.joinToString(",", transform = ::song)}]}"""
}
