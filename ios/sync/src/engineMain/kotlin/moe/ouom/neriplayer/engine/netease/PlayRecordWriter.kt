package moe.ouom.neriplayer.engine.netease

import java.nio.charset.StandardCharsets
import kotlin.random.Random
import moe.ouom.neriplayer.common.json.JsonUtil
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseClientLogCipher
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_CLIENT_LOG_REFERER
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_CLIENT_LOG_UPLOAD_URL
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_CLIENT_LOG_USER_AGENT
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_DEVICE_NAME_URL
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobble
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobbleDeviceNaming
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobbleIdentity
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseClientLogProfile
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseDeviceNameHeader
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseDeviceNamePayload
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseScrobbleRecords
import moe.ouom.neriplayer.platform.netease.api.request.neteaseClientLogAccepted
import moe.ouom.neriplayer.platform.netease.api.request.neteaseClientLogCookieHeader
import moe.ouom.neriplayer.platform.netease.api.request.neteaseClientLogFileName
import moe.ouom.neriplayer.platform.netease.api.request.neteaseClientLogMeta
import moe.ouom.neriplayer.platform.netease.api.request.neteaseEapiCookieHeader

/** 要写进网易云听歌记录的一次播放；时长按整秒，不知道总长时写 0 */
class PlayRecord(val songId: Long, val heardSeconds: Long, val durationSeconds: Long, val completed: Boolean)

/** 一份等着上传的加密日志 */
class PlayRecordUpload(val fileName: String, val payload: ByteArray, val headers: Map<String, String>) {
    /** 回执里点名收下了这个文件才算成功 */
    fun isAccepted(response: String): Boolean = neteaseClientLogAccepted(response, fileName)
}

/** 给播放设备起名的请求，[json] 还要按网易云的方式加密 */
class DeviceNaming(val url: String, val json: String, val headers: Map<String, String>)

/** 把一次收听写成网易云认得的日志；格式和加密与安卓是同一份代码，联网交给调用的一方 */
class PlayRecordWriter(private val now: () -> Long) {
    private val naming = NeteaseScrobbleDeviceNaming()

    /** 这台设备还没起过名字时返回起名的请求。结果用 [recordNaming] 告诉这里 */
    fun namingRequest(session: Map<String, String>, deviceName: String): DeviceNaming? {
        val identity = identity(session, deviceName)
        val time = now()
        if (!naming.shouldName(identity.deviceId, time)) return null
        val header = buildNeteaseDeviceNameHeader(identity, time, Random.nextInt(10_000))
        return DeviceNaming(
            url = NETEASE_DEVICE_NAME_URL,
            json = JsonUtil.toJson(buildNeteaseDeviceNamePayload(identity, header)),
            headers = mapOf("User-Agent" to NETEASE_CLIENT_LOG_USER_AGENT, "Cookie" to neteaseEapiCookieHeader(header))
        )
    }

    fun recordNaming(session: Map<String, String>, deviceName: String, accepted: Boolean) =
        naming.record(identity(session, deviceName).deviceId, accepted, now())

    /** 先是“开始播放”，再是“播放时长”，要按顺序各自上传 */
    fun uploads(record: PlayRecord, session: Map<String, String>, deviceName: String): List<PlayRecordUpload> {
        val time = now()
        val profile = buildNeteaseClientLogProfile(identity(session, deviceName), time)
        val headers = mapOf(
            "User-Agent" to NETEASE_CLIENT_LOG_USER_AGENT,
            "Referer" to NETEASE_CLIENT_LOG_REFERER,
            "Cookie" to neteaseClientLogCookieHeader(profile)
        )
        val scrobble = NeteaseScrobble(record.songId, record.heardSeconds, record.durationSeconds, record.completed)
        return buildNeteaseScrobbleRecords(scrobble, time / 1000L).map { text ->
            PlayRecordUpload(
                fileName = neteaseClientLogFileName(Random.nextInt(), Random.nextLong()),
                payload = NeteaseClientLogCipher.encode(neteaseClientLogMeta(profile), text.toByteArray(StandardCharsets.UTF_8)),
                headers = headers
            )
        }
    }

    private fun identity(session: Map<String, String>, deviceName: String) =
        NeteaseScrobbleIdentity(session["MUSIC_U"].orEmpty(), session, deviceName)

    companion object {
        const val UPLOAD_URL: String = NETEASE_CLIENT_LOG_UPLOAD_URL
    }
}
