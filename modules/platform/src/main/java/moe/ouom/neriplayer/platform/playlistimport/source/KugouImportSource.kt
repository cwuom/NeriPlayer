package moe.ouom.neriplayer.platform.playlistimport.source

import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import org.json.JSONArray
import org.json.JSONObject

private const val KUGOU_SPECIAL_PAGE_SIZE = 300
private const val KUGOU_COLLECTION_PAGE_SIZE = 100
private const val KUGOU_SPECIAL_SONGS_URL = "http://mobilecdn.kugou.com/api/v3/special/song"
private const val KUGOU_SPECIAL_INFO_URL = "http://mobilecdn.kugou.com/api/v3/special/info"
private const val KUGOU_COLLECTION_SONGS_URL = "http://pubsongscdn.tx.kugou.com/v2/get_other_list_file"
private const val KUGOU_COLLECTION_INFO_URL = "https://mobiles.kugou.com/api/v5/special/info_v2"
private const val KUGOU_DECODE_URL = "https://t.kugou.com/v1/songlist/batch_decode"
private const val KUGOU_CODE_URL = "http://t.kugou.com/command/"

/** 网页端接口要求请求头和参数里的这几个值一致，具体是多少无所谓 */
private const val KUGOU_WEB_CLIENT_TIME = "1586163242519"
private const val KUGOU_CODE_TYPE_PLAYLIST = 2
private val kugouMobileHeaders = mapOf(
    "User-Agent" to IMPORT_MOBILE_USER_AGENT,
    "Referer" to "https://m.kugou.com/"
)

/** 酷狗歌单有三种编号：老的数字歌单号、分享链接里的 gcid，以及 gcid 解出来的全局歌单号 */
internal class KugouImportSource(private val http: ImportHttp) {
    suspend fun special(id: Long): RemoteImportPlaylist? {
        val songs = collectImportPages { pageIndex ->
            val params = "specialid=$id&page=${pageIndex + 1}&pagesize=$KUGOU_SPECIAL_PAGE_SIZE&version=9108&area_code=1"
            parseKugouSpecialSongs(http.get("$KUGOU_SPECIAL_SONGS_URL?$params"))
        }
        if (songs.entries.isEmpty()) return null
        val name = optional { parseKugouSpecialName(http.get("$KUGOU_SPECIAL_INFO_URL?specialid=$id")) }
        return songs.toRemotePlaylist(name.orEmpty())
    }

    suspend fun collection(gcid: String): RemoteImportPlaylist? {
        val body = """{"ret_info":1,"data":[{"id":"$gcid","id_type":2}]}"""
        val params = "dfid=-&appid=1005&mid=0&clientver=20109&clienttime=640612895&uuid=-"
        val raw = http.postJson(
            url = signedKugouUrl(KUGOU_DECODE_URL, params, KugouSignPlatform.ANDROID, body),
            json = body,
            headers = kugouMobileHeaders
        )
        return parseKugouDecodedCollectionId(raw)?.let { globalCollection(it) }
    }

    suspend fun globalCollection(globalCollectionId: String): RemoteImportPlaylist? {
        val songs = collectImportPages { pageIndex ->
            val params = "specialid=0&need_sort=1&module=CloudMusic&clientver=11409" +
                "&pagesize=$KUGOU_COLLECTION_PAGE_SIZE&global_collection_id=$globalCollectionId" +
                "&userid=0&page=${pageIndex + 1}&type=1&area_code=1&appid=1005"
            parseKugouCollectionSongs(http.get(signedKugouUrl(KUGOU_COLLECTION_SONGS_URL, params)))
        }
        if (songs.entries.isEmpty()) return null
        return songs.toRemotePlaylist(optional { collectionName(globalCollectionId) }.orEmpty())
    }

    /** 酷狗码既可能指向歌单，也可能直接带一份歌曲列表 */
    suspend fun code(code: String): RemoteImportPlaylist? {
        val body = JSONObject()
            .put("appid", 1001)
            .put("clientver", 9020)
            .put("mid", "21511157a05844bd085308bc76ef3343")
            .put("clienttime", 640612895)
            .put("key", "36164c4015e704673c588ee202b9ecb8")
            .put("data", code)
        val headers = mapOf(
            "KG-RC" to "1",
            "KG-THash" to "network_super_call.cpp:3676261689:379",
            "User-Agent" to ""
        )
        val data = parseImportJson(http.postJson(KUGOU_CODE_URL, body.toString(), headers))?.optJSONObject("data")
            ?: return null
        val info = data.optJSONObject("info") ?: return null
        val globalId = info.importText("global_collection_id")
        return when {
            globalId.isNotEmpty() -> globalCollection(globalId)
            info.optInt("type") == KUGOU_CODE_TYPE_PLAYLIST && info.optLong("id") > 0L -> special(info.optLong("id"))
            else -> parseKugouFileNameEntries(data.optJSONArray("list"))
                .takeIf { it.isNotEmpty() }
                ?.let { RemoteImportPlaylist(name = info.importText("name"), entries = it) }
        }
    }

    private suspend fun collectionName(globalCollectionId: String): String? {
        val params = "appid=1058&specialid=0&global_specialid=$globalCollectionId&format=jsonp&srcappid=2919" +
            "&clientver=20000&clienttime=$KUGOU_WEB_CLIENT_TIME&mid=$KUGOU_WEB_CLIENT_TIME" +
            "&uuid=$KUGOU_WEB_CLIENT_TIME&dfid=-"
        val headers = mapOf(
            "mid" to KUGOU_WEB_CLIENT_TIME,
            "clienttime" to KUGOU_WEB_CLIENT_TIME,
            "dfid" to "-",
            "Referer" to "https://m3ws.kugou.com/share/index.php",
            "User-Agent" to IMPORT_MOBILE_USER_AGENT
        )
        return parseKugouSpecialName(
            http.get(signedKugouUrl(KUGOU_COLLECTION_INFO_URL, params, KugouSignPlatform.WEB), headers)
        )
    }

    /** 歌单名只是锦上添花，取不到不该让整张歌单导入失败 */
    private suspend fun <T> optional(block: suspend () -> T?): T? {
        return try {
            block()
        } catch (_: java.io.IOException) {
            null
        }
    }
}

internal fun parseKugouSpecialSongs(raw: String): ImportSongPage? {
    val data = parseImportJson(raw)?.optJSONObject("data") ?: return null
    return ImportSongPage(parseKugouFileNameEntries(data.optJSONArray("info")), data.optInt("total"))
}

internal fun parseKugouFileNameEntries(songs: JSONArray?): List<PlaylistImportEntry> {
    return songs.importObjects().mapNotNull { song ->
        val fileName = song.importText("filename").ifEmpty { song.importText("name") }
        val (artist, title) = splitKugouFileName(fileName)
        if (title.isEmpty()) return@mapNotNull null
        PlaylistImportEntry(
            title = title,
            artist = artist.replace('、', '/'),
            durationMs = song.optLong("duration") * 1_000L,
            raw = fileName
        )
    }
}

internal fun parseKugouCollectionSongs(raw: String): ImportSongPage? {
    val data = parseImportJson(raw)?.optJSONObject("data") ?: return null
    val entries = data.optJSONArray("info").importObjects().mapNotNull { song ->
        val fileName = song.importText("name")
        val (fileArtist, title) = splitKugouFileName(fileName)
        if (title.isEmpty()) return@mapNotNull null
        val singers = song.optJSONArray("singerinfo").importObjects()
            .map { it.importText("name") }
            .filter { it.isNotEmpty() }
        PlaylistImportEntry(
            title = title,
            artist = singers.joinToString("/").ifEmpty { fileArtist.replace('、', '/') },
            album = song.optJSONObject("albuminfo")?.importText("name").orEmpty(),
            durationMs = song.optLong("timelen"),
            raw = fileName
        )
    }
    return ImportSongPage(entries, data.optInt("count"))
}

internal fun parseKugouDecodedCollectionId(raw: String): String? {
    return parseImportJson(raw)
        ?.optJSONObject("data")
        ?.optJSONArray("list")
        ?.optJSONObject(0)
        ?.importText("global_collection_id")
        ?.takeIf { it.isNotEmpty() }
}

internal fun parseKugouSpecialName(raw: String): String? {
    return parseImportJson(raw)?.optJSONObject("data")?.importText("specialname")?.takeIf { it.isNotEmpty() }
}
