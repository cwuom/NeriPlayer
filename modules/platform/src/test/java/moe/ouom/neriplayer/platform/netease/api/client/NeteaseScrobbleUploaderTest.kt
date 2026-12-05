package moe.ouom.neriplayer.platform.netease.api.client

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseClientLogCipher
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseClientLogEntropy
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_CLIENT_LOG_UPLOAD_URL
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_DEVICE_NAME_URL
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobble
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobbleDeviceNaming
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobbleIdentity
import okhttp3.MultipartBody
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseScrobbleUploaderTest {
    private val identity = NeteaseScrobbleIdentity("MUSICU", mapOf("__csrf" to "csrf", "NMTID" to "nmtid"), "一加 15")
    private val scrobble = NeteaseScrobble(songId = 186016L, listenedSec = 200L, durationSec = 269L, completed = true)
    private val key = ByteArray(32) { (0x11 + it).toByte() }
    private val uuid = ByteArray(16) { (0x40 + it).toByte() }

    private val requests = mutableListOf<Request>()
    private var nameResponse: () -> String = { """{"code":200,"data":{}}""" }
    private var acceptUploads = true

    private val transport: suspend (Request) -> String = { request ->
        requests += request
        if (request.url.toString() == NETEASE_DEVICE_NAME_URL) {
            nameResponse()
        } else {
            val accepted = if (acceptUploads) "\"${fileName(request)}\"" else ""
            """{"code":200,"data":{"successfiles":[$accepted]}}"""
        }
    }

    private fun uploader(naming: NeteaseScrobbleDeviceNaming = NeteaseScrobbleDeviceNaming()) = NeteaseScrobbleUploader(
        naming = naming,
        clock = { 1_700_000_000_123L },
        random = SecureRandom(),
        entropy = { NeteaseClientLogEntropy(key, uuid, 0x0102) }
    )

    @Test
    fun `names the device then uploads play view and play duration as desktop logs`() = runTest {
        uploader().upload(identity, scrobble, transport)

        assertEquals(
            listOf(NETEASE_DEVICE_NAME_URL, NETEASE_CLIENT_LOG_UPLOAD_URL, NETEASE_CLIENT_LOG_UPLOAD_URL),
            requests.map { it.url.toString() }
        )
        val uploads = requests.drop(1)
        uploads.forEach { request ->
            val cookie = request.header("Cookie").orEmpty()
            assertTrue(cookie.contains("deviceId=${identity.deviceId}"))
            assertTrue(cookie.contains("mode=%E4%B8%80%E5%8A%A0%2015"))
            assertTrue(cookie.contains("os=pc"))
            assertEquals("https://music.163.com/di", request.header("Referer"))
            assertTrue(request.header("User-Agent").orEmpty().contains("NeteaseMusicDesktop/"))
        }
        val (plvMeta, plvRecord) = decrypt(uploads[0])
        val (_, pldRecord) = decrypt(uploads[1])
        assertEquals(identity.deviceId, JSONObject(plvMeta).getString("deviceId"))
        assertEquals("一加 15", JSONObject(plvMeta).getString("mode"))
        assertTrue(plvRecord.startsWith("1700000000\u0001_plv\u0001"))
        assertTrue(pldRecord.startsWith("1700000000\u0001_pld\u0001"))
        assertEquals(200, JSONObject(pldRecord.substringAfterLast('\u0001')).getInt("time"))
    }

    @Test
    fun `a receipt that does not name the file fails before the duration log is sent`() = runTest {
        acceptUploads = false

        val error = runCatching { uploader().upload(identity, scrobble, transport) }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals(2, requests.size)
    }

    @Test
    fun `device naming failures never block the listening logs and are not retried on every song`() = runTest {
        nameResponse = { throw IOException("timeout") }
        val uploader = uploader()

        uploader.upload(identity, scrobble, transport)
        uploader.upload(identity, scrobble, transport)

        assertEquals(1, requests.count { it.url.toString() == NETEASE_DEVICE_NAME_URL })
        assertEquals(4, requests.count { it.url.toString() == NETEASE_CLIENT_LOG_UPLOAD_URL })
    }

    @Test
    fun `rejected device naming is remembered like a failure`() = runTest {
        nameResponse = { """{"code":400,"message":"参数错误"}""" }
        val naming = NeteaseScrobbleDeviceNaming()

        uploader(naming).upload(identity, scrobble, transport)

        assertTrue(naming.shouldName(identity.deviceId, nowMs = 1_700_000_000_123L + 60 * 60 * 1000L))
        assertFalse(naming.shouldName(identity.deviceId, nowMs = 1_700_000_000_123L))
    }

    @Test
    fun `invalid songs are rejected before any request`() {
        assertThrows(IllegalArgumentException::class.java) { NeteaseScrobble(0L, 1L, 0L, true) }
        assertTrue(requests.isEmpty())
    }

    private fun fileName(request: Request): String {
        val disposition = (request.body as MultipartBody).part(0).headers?.get("Content-Disposition").orEmpty()
        return disposition.substringAfter("filename=\"").substringBefore('"')
    }

    /** 用固定熵里的明文密钥解开正文，用头里的包裹密钥解开元数据 */
    private fun decrypt(request: Request): Pair<String, String> {
        val part = (request.body as MultipartBody).part(0)
        val bytes = Buffer().also(part.body::writeTo).readByteArray()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = header.getShort(8).toInt() and 0xffff
        val nonce = bytes.copyOfRange(10, 22)
        val counter = header.getInt(22) ushr 2
        val wrappedKey = bytes.copyOfRange(26, 58)
        val metaSize = header.getShort(72).toInt() and 0xffff
        val meta = NeteaseClientLogCipher.chacha20(wrappedKey, counter, nonce, bytes.copyOfRange(74, 74 + metaSize))
        val frameSize = header.getShort(headerSize).toInt() and 0xffff
        val frame = bytes.copyOfRange(headerSize + 6, headerSize + 6 + frameSize)
        val zstd = NeteaseClientLogCipher.chacha20(key, counter, nonce, frame)
        // 9 字节帧头加 3 字节 Raw 块头之后就是原文
        return String(meta, Charsets.UTF_8) to String(zstd.copyOfRange(12, zstd.size), Charsets.UTF_8)
    }
}
