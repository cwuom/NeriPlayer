package moe.ouom.neriplayer.platform.netease.api.request

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import moe.ouom.neriplayer.common.json.JsonUtil
import org.json.JSONObject

/*
 * 听歌打卡走桌面客户端的加密日志上传（_plv 记播放，_pld 记时长），参照
 * NeteaseCloudMusicApiEnhanced/api-enhanced 的 module/scrobble_v1.js、util/ncbl.js，
 * 设备命名参照 CurrentMusic 的 backend/cm_ncm.py，设备名用手机自己的名称。
 * 旧的 clientlog eapi/feedback/weblog 每次启动换一个随机 deviceId 且不带设备名，
 * 网易云「全部播放记录」里显示为未知设备，几天后被清理（#858）。
 */
internal const val NETEASE_CLIENT_LOG_UPLOAD_URL =
    "https://clientlog3.music.163.com/api/clientlog/encrypt/upload?multiupload=true"
internal const val NETEASE_DEVICE_NAME_URL = "https://interfacepc.music.163.com/eapi/deviceinfo/center/upload"
internal const val NETEASE_SCROBBLE_FALLBACK_DEVICE_NAME = "NeriPlayer"
// 网易云对设备名长度的限制未知，按常见机型名留足余量
private const val DEVICE_NAME_MAX_LENGTH = 32

private const val DESKTOP_APP_VERSION = "3.1.35"
private const val DESKTOP_VERSION_CODE = "205293"
private const val DESKTOP_OS_VERSION = "Microsoft-Windows-10-Professional-build-19045-64bit"
internal const val NETEASE_CLIENT_LOG_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Safari/537.36 " +
        "Chrome/91.0.4472.164 NeteaseMusicDesktop/$DESKTOP_APP_VERSION"
internal const val NETEASE_CLIENT_LOG_REFERER = "https://music.163.com/di"

private const val DEVICE_ID_SALT = "neriplayer-scrobble-device:"
private const val RECORD_SEPARATOR = '\u0001'

/** 一次收听：时长都按整秒，durationSec 未知时为 0 */
internal data class NeteaseScrobble(
    val songId: Long,
    val listenedSec: Long,
    val durationSec: Long,
    val completed: Boolean
) {
    init {
        require(songId > 0L) { "songId must be positive" }
    }
}

/**
 * 上报所用的账号与设备身份。sessionCookies 是 music.163.com 请求实际带的 Cookie，
 * 只从中取会话标识，设备字段一律由这里统一给出，避免混入网页端的 os=pc / appver。
 * deviceName 是给人看的本机名称，网易云的播放记录里按它显示设备。
 */
internal class NeteaseScrobbleIdentity(
    val musicU: String,
    val sessionCookies: Map<String, String>,
    deviceName: String
) {
    val deviceName: String = neteaseScrobbleDeviceName(deviceName)
    val deviceId: String = neteaseScrobbleDeviceId(musicU, this.deviceName)
    val csrf: String get() = sessionCookies["__csrf"].orEmpty()

    override fun toString(): String = "NeteaseScrobbleIdentity(redacted)"
}

/** 用户自定义的设备名可能很长或带换行，只留可显示的部分；一个字都不剩时退回应用名 */
internal fun neteaseScrobbleDeviceName(raw: String): String {
    val printable = raw.filterNot { it.isISOControl() }.trim()
    if (printable.isEmpty()) return NETEASE_SCROBBLE_FALLBACK_DEVICE_NAME
    if (printable.length <= DEVICE_NAME_MAX_LENGTH) return printable
    // 不能把代理对从中间截断
    val end = if (printable[DEVICE_NAME_MAX_LENGTH - 1].isHighSurrogate()) DEVICE_NAME_MAX_LENGTH - 1 else DEVICE_NAME_MAX_LENGTH
    return printable.substring(0, end).trimEnd()
}

/**
 * 同一登录态的同一台手机始终落在同一台"设备"上，换号、重新登录或改设备名才会换；
 * 不能每次启动随机生成，否则每次都是一台没有名字的新设备。
 * 设备名参与计算，同一账号登录在两台手机上时各算各的设备。
 */
internal fun neteaseScrobbleDeviceId(musicU: String, deviceName: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest((DEVICE_ID_SALT + deviceName + '\u0000' + musicU).toByteArray(StandardCharsets.UTF_8))
    return buildString(32) {
        for (index in 0 until 16) {
            val value = digest[index].toInt() and 0xff
            append(UPPER_HEX_DIGITS[value ushr 4]).append(UPPER_HEX_DIGITS[value and 0x0f])
        }
    }
}

private const val UPPER_HEX_DIGITS = "0123456789ABCDEF"

/** 先 _plv 后 _pld，各自单独上传；时间戳是秒 */
internal fun buildNeteaseScrobbleRecords(scrobble: NeteaseScrobble, nowSec: Long): List<String> {
    val atLeastOne = maxOf(1L, scrobble.listenedSec)
    val listened = if (scrobble.durationSec > 0L) minOf(atLeastOne, scrobble.durationSec) else atLeastOne
    // 时长未知时与 api-enhanced 一样用收听时长代替
    val resourceTime = scrobble.durationSec.takeIf { it > 0L } ?: listened
    val playView = commonRecordFields(scrobble.songId, resourceTime).apply { put("app_mode", 2) }
    val playDuration = commonRecordFields(scrobble.songId, resourceTime).apply {
        put("app_mode", 1)
        put("time", listened)
        put("realtime", listened)
        put("end", if (scrobble.completed) "playend" else "interrupt")
    }
    return listOf("_plv" to playView, "_pld" to playDuration).map { (action, fields) ->
        "$nowSec$RECORD_SEPARATOR$action$RECORD_SEPARATOR${JsonUtil.toJsonValue(fields)}"
    }
}

/*
 * 不知道的值不编造：不带码率、会员类型、fee，也不带伪造的 UI 来源路径（_addrefer）。
 * 没有可靠的歌单来源，与 api-enhanced 一样以歌曲本身作为来源。
 */
private fun commonRecordFields(songId: Long, resourceTime: Long): LinkedHashMap<String, Any> = linkedMapOf(
    "mode" to "circulation",
    "download" to 0,
    "alg" to "",
    "status" to "front",
    "id" to songId.toString(),
    "type" to "song",
    "is_listentogether" to 0,
    "source" to "list",
    "is_heart" to 0,
    "resource_ratio" to "",
    "resource_time" to resourceTime,
    "musiceffect_id" to "",
    "file" to 4,
    "rightSource" to 0,
    "sourceId" to songId.toString(),
    "sourcetype" to "track",
    "libra_abt" to "",
    "channel" to "netease",
    "curStartChannel" to ""
)

/**
 * NCBL 加密元数据与 HTTP Cookie 必须是同一份桌面端配置。
 * mode 是桌面端日志里的设备名，网易云据此显示播放设备。
 */
internal fun buildNeteaseClientLogProfile(identity: NeteaseScrobbleIdentity, nowMs: Long): LinkedHashMap<String, String> {
    val cookies = identity.sessionCookies
    return linkedMapOf(
        "JSESSIONID-WYYY" to cookies["JSESSIONID-WYYY"].orEmpty(),
        "MUSIC_U" to identity.musicU,
        "NMTID" to cookies["NMTID"].orEmpty(),
        "WEVNSM" to "1.0.0",
        "WNMCID" to (cookies["WNMCID"] ?: "${identity.deviceId.take(6).lowercase(Locale.ROOT)}.$nowMs.01.0"),
        "__csrf" to identity.csrf,
        "_iuqxldmzr_" to "33",
        "_ntes_nnid" to (cookies["_ntes_nnid"] ?: ","),
        "_ntes_nuid" to cookies["_ntes_nuid"].orEmpty(),
        "appver" to "$DESKTOP_APP_VERSION.$DESKTOP_VERSION_CODE",
        "channel" to "netease",
        "clientSign" to "",
        "deviceId" to identity.deviceId,
        "mode" to identity.deviceName,
        "ntes_kaola_ad" to "1",
        "os" to "pc",
        "osver" to DESKTOP_OS_VERSION
    )
}

internal fun neteaseClientLogMeta(profile: Map<String, String>): ByteArray =
    JsonUtil.toJsonValue(profile).toByteArray(StandardCharsets.UTF_8)

/**
 * 与桌面端一致，普通值不做 URL 编码。设备名可能带中文或空格，OkHttp 不允许非 ASCII 的请求头，
 * 这类值按 encodeURIComponent 编码，加密元数据里仍是原文。
 */
internal fun neteaseClientLogCookieHeader(profile: Map<String, String>): String {
    val cookies = LinkedHashMap(profile)
    cookies["__remember_me"] = "true"
    return cookies.entries.joinToString("; ") { (name, value) ->
        "$name=${if (value.all(::isRawCookieChar)) value else encodeCookiePart(value)}"
    }
}

// 桌面端原样发送的 _ntes_nnid="," 也要保持原样，所以只排除空格、分号和非 ASCII
private fun isRawCookieChar(char: Char): Boolean = char in '!'..'~' && char != ';'

internal fun neteaseClientLogFileName(prefixSeed: Int, suffixSeed: Long): String {
    val prefix = 10_000 + Math.floorMod(prefixSeed, 90_000)
    val suffix = 1L + Math.floorMod(suffixSeed, 0xffffffffL)
    return "op_${prefix}_0_$suffix"
}

/** 只有回执里点名接收了这个文件才算成功；code=200 本身不代表日志被收下 */
internal fun neteaseClientLogAccepted(raw: String, fileName: String): Boolean {
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return false
    if (root.optInt("code", -1) != 200) return false
    val accepted = root.optJSONObject("data")?.optJSONArray("successfiles") ?: return false
    for (index in 0 until accepted.length()) {
        if (accepted.optString(index) == fileName) return true
    }
    return false
}

/** 设备中心命名用 eapi，header 字段与 Cookie 必须一致，设备字段和日志上传相同 */
internal fun buildNeteaseDeviceNameHeader(
    identity: NeteaseScrobbleIdentity,
    nowMs: Long,
    requestSuffix: Int
): Map<String, String> = linkedMapOf(
    "osver" to DESKTOP_OS_VERSION,
    "deviceId" to identity.deviceId,
    "os" to "pc",
    "appver" to "$DESKTOP_APP_VERSION.$DESKTOP_VERSION_CODE",
    "versioncode" to "140",
    "mobilename" to identity.deviceName,
    "buildver" to (nowMs / 1000L).toString(),
    "resolution" to "1920x1080",
    "__csrf" to identity.csrf,
    "channel" to "netease",
    "requestId" to "${nowMs}_${Math.floorMod(requestSuffix, 10_000).toString().padStart(4, '0')}",
    "MUSIC_U" to identity.musicU
)

internal fun buildNeteaseDeviceNamePayload(identity: NeteaseScrobbleIdentity, header: Map<String, String>): Map<String, Any> =
    linkedMapOf("deviceName" to identity.deviceName, "header" to header, "e_r" to false)

internal fun neteaseEapiCookieHeader(header: Map<String, String>): String =
    header.entries.joinToString("; ") { (name, value) -> "${encodeCookiePart(name)}=${encodeCookiePart(value)}" }

private const val COOKIE_HEX_DIGITS = "0123456789ABCDEF"
private const val COOKIE_UNRESERVED = "-_.!~*'()"

// 与 api-enhanced 的 encodeURIComponent 保持一致
private fun encodeCookiePart(value: String): String = buildString {
    value.toByteArray(StandardCharsets.UTF_8).forEach { byte ->
        val code = byte.toInt() and 0xff
        val char = code.toChar()
        if (code < 0x80 && (char.isLetterOrDigit() || char in COOKIE_UNRESERVED)) {
            append(char)
        } else {
            append('%').append(COOKIE_HEX_DIGITS[code shr 4]).append(COOKIE_HEX_DIGITS[code and 0x0f])
        }
    }
}

/**
 * 设备命名只是让播放记录显示设备名，失败不能挡住听歌上报；
 * 同一设备成功一次就不再请求，失败后隔一段时间再试，避免每首歌都多打一次接口。
 */
internal class NeteaseScrobbleDeviceNaming(private val retryAfterMs: Long = 60 * 60 * 1000L) {
    private var namedDeviceId: String? = null
    private var failedDeviceId: String? = null
    private var failedAtMs = 0L

    @Synchronized
    fun shouldName(deviceId: String, nowMs: Long): Boolean {
        if (namedDeviceId == deviceId) return false
        val sinceFailure = nowMs - failedAtMs
        // 系统时间被往回调时不要一直卡在冷却里
        return failedDeviceId != deviceId || sinceFailure < 0L || sinceFailure >= retryAfterMs
    }

    @Synchronized
    fun record(deviceId: String, named: Boolean, nowMs: Long) {
        if (named) {
            namedDeviceId = deviceId
            failedDeviceId = null
        } else {
            failedDeviceId = deviceId
            failedAtMs = nowMs
        }
    }
}
