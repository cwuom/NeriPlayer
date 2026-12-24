package moe.ouom.neriplayer.platform.subsonic.repository

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
import moe.ouom.neriplayer.platform.youtube.api.transport.isTrustedYouTubeHost
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** 服务器上保存的网络电台；声音由电台自己的地址提供，不经过音乐服务器 */
internal class SubsonicRadio(private val repository: SubsonicRepository, private val client: SubsonicClient) {
    suspend fun stations(profileId: String): List<SongItem> = rows(profileId).map { row ->
        val id = row.getString("id")
        // 不同服务器分别用过 homePageUrl 和 homepageUrl
        val site = sequenceOf("homePageUrl", "homepageUrl", "streamUrl").firstNotNullOfOrNull { row.optString(it).toHttpUrlOrNull() }
        ServerRadioRef(profileId, id).toSong(row.optString("name").ifBlank { id }, site?.host.orEmpty(), repository.cover(profileId, row))
    }

    /** 地址可能被管理员改过，每次播放都重新读取 */
    suspend fun playback(ref: ServerRadioRef): SongUrlResult {
        if (repository.accounts.profile(ref.profileId) == null) return SongUrlResult.RequiresLogin
        val address = rows(ref.profileId).firstOrNull { it.optString("id") == ref.stationId }?.optString("streamUrl")
            ?.toHttpUrlOrNull()?.takeIf { it.isStationAddress }
        val file = if (address?.isStationPlaylist == true) client.smallText(address) ?: (address to "") else null
        // .m3u 里也可能直接就是 HLS 的分段列表，这时要播放的是这个文件本身
        val segments = file?.second?.contains(HLS_TAG) == true
        val stream = if (file == null || segments) address else firstStationStream(file.second, file.first)?.takeIf { it.isStationAddress }
        if (stream == null) {
            NPLogger.w(TAG, "电台没有可播放的地址: profile=${ref.profileId}, station=${ref.stationId}, found=${address != null}")
            return SongUrlResult.Failure
        }
        return SongUrlResult.Success(url = stream.toString(), mimeType = HLS_MIME.takeIf { segments }, cacheKeyOverride = ref.cacheKey)
    }

    private suspend fun rows(profileId: String): List<JSONObject> =
        repository.call(profileId, "getInternetRadioStations").optJSONObject("internetRadioStations")
            ?.collectionRows("internetRadioStation").orEmpty()

    private companion object {
        const val TAG = "NERI-SubsonicRadio"
        const val HLS_TAG = "#EXT-X-"
        const val HLS_MIME = "application/x-mpegURL"
    }
}

/** 应用会给发往 YouTube 的请求和自己的资源引用带上登录信息，服务器上填的电台地址不能借到它 */
private val HttpUrl.isStationAddress: Boolean
    get() = !isTrustedYouTubeHost(host) && host != ServerSongRef.RESOURCE_HOST

/** 电台网站常给 .pls 或 .m3u 文件，里面才是真正的音频地址；.m3u8 由播放器自己处理 */
private val HttpUrl.isStationPlaylist: Boolean
    get() = encodedPath.substringAfterLast('.', "").lowercase() in setOf("pls", "m3u")

private val NAMED_ENTRY = Regex("file\\d*\\s*=\\s*(.*)", RegexOption.IGNORE_CASE)

/** 完整的地址优先；一个都没有时，相对地址按列表文件自己的地址 [base] 算 */
internal fun firstStationStream(playlist: String, base: HttpUrl): HttpUrl? {
    val lines = playlist.removePrefix("\uFEFF").lines().map(String::trim)
    // .pls 里只有 File1= 这样的行是地址，其余是标题和数量
    val named = lines.mapNotNull { NAMED_ENTRY.matchEntire(it)?.groupValues?.get(1) }
    val entries = if (named.isNotEmpty() || lines.any { it.equals("[playlist]", ignoreCase = true) }) named
        else lines.filterNot { it.startsWith("#") || it.startsWith("<") }
    return entries.firstNotNullOfOrNull { it.toHttpUrlOrNull() }
        ?: entries.filter(String::isNotEmpty).firstNotNullOfOrNull(base::resolve)
}
