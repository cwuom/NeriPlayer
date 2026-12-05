package moe.ouom.neriplayer.platform.netease.api.client

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseClientLogCipher
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseClientLogEntropy
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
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
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private const val TAG = "NERI-NeteaseScrobble"

/**
 * 把一次收听写进网易云：先给播放设备命名，再依次上传 _plv、_pld 两份加密日志。
 * execute 背后的客户端必须不带 CookieJar：Cookie 头要与加密元数据里的设备配置完全一致。
 */
internal class NeteaseScrobbleUploader(
    private val naming: NeteaseScrobbleDeviceNaming = NeteaseScrobbleDeviceNaming(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val entropy: () -> NeteaseClientLogEntropy = { NeteaseClientLogEntropy.random(random) }
) {
    @Throws(IOException::class)
    suspend fun upload(
        identity: NeteaseScrobbleIdentity,
        scrobble: NeteaseScrobble,
        execute: suspend (Request) -> String
    ) {
        nameDeviceIfNeeded(identity, execute)
        val nowMs = clock()
        val profile = buildNeteaseClientLogProfile(identity, nowMs)
        buildNeteaseScrobbleRecords(scrobble, nowMs / 1000L).forEach { record ->
            uploadRecord(profile, record, execute)
        }
    }

    private suspend fun uploadRecord(profile: Map<String, String>, record: String, execute: suspend (Request) -> String) {
        val fileName = neteaseClientLogFileName(random.nextInt(), random.nextLong())
        val payload = NeteaseClientLogCipher.encode(
            meta = neteaseClientLogMeta(profile),
            body = record.toByteArray(StandardCharsets.UTF_8),
            entropy = entropy()
        )
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, payload.toRequestBody("multipart/form-data".toMediaType()))
            .build()
        val request = Request.Builder()
            .url(NETEASE_CLIENT_LOG_UPLOAD_URL)
            .header("User-Agent", NETEASE_CLIENT_LOG_USER_AGENT)
            .header("Referer", NETEASE_CLIENT_LOG_REFERER)
            .header("Cookie", neteaseClientLogCookieHeader(profile))
            .post(body)
            .build()
        val raw = execute(request)
        if (!neteaseClientLogAccepted(raw, fileName)) {
            val code = runCatching { JSONObject(raw).optInt("code", -1) }.getOrDefault(-1)
            throw IOException("NetEase client log not accepted: code=$code")
        }
    }

    private suspend fun nameDeviceIfNeeded(identity: NeteaseScrobbleIdentity, execute: suspend (Request) -> String) {
        val startedAtMs = clock()
        if (!naming.shouldName(identity.deviceId, startedAtMs)) return
        val named = try {
            requestDeviceName(identity, startedAtMs, execute)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "device naming failed: ${error.javaClass.simpleName}")
            false
        }
        naming.record(identity.deviceId, named, clock())
    }

    private suspend fun requestDeviceName(
        identity: NeteaseScrobbleIdentity,
        nowMs: Long,
        execute: suspend (Request) -> String
    ): Boolean {
        val url = NETEASE_DEVICE_NAME_URL.toHttpUrl()
        val header = buildNeteaseDeviceNameHeader(identity, nowMs, random.nextInt(10_000))
        val form = FormBody.Builder(StandardCharsets.UTF_8).apply {
            NeteaseCrypto.eApiEncrypt(url.encodedPath, buildNeteaseDeviceNamePayload(identity, header))
                .forEach { (name, value) -> add(name, value) }
        }.build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", NETEASE_CLIENT_LOG_USER_AGENT)
            .header("Cookie", neteaseEapiCookieHeader(header))
            .post(form)
            .build()
        val raw = execute(request)
        val code = runCatching { JSONObject(raw).optInt("code", -1) }.getOrDefault(-1)
        if (code != 200) NPLogger.w(TAG, "device naming rejected: code=$code")
        return code == 200
    }
}
