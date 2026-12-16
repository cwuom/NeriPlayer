package moe.ouom.neriplayer.platform.netease.api.playback.parser

import moe.ouom.neriplayer.common.logging.NPLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * 统一解析网易云播放响应，避免把 JSONObject.NULL 误当成字符串 "null"
 */
object NeteasePlaybackResponseParser {
    private const val TAG = "NERI-NeteasePlayback"

    sealed class PlaybackResult {
        data class Success(
            val url: String,
            val type: String?,
            val level: String? = null,
            val bitrateKbps: Int? = null,
            val notice: Notice? = null,
            val contentLength: Long? = null,
            val songId: Long? = null,
            val durationMs: Long? = null,
            val contentMd5: String? = null
        ) : PlaybackResult()

        object RequiresLogin : PlaybackResult()

        /** [requiresPurchase] 区分会员/付费歌曲和无版权，二者都归为 NO_PERMISSION，但给用户的提示不同 */
        data class Failure(
            val reason: FailureReason = FailureReason.UNKNOWN,
            val requiresPurchase: Boolean = false
        ) : PlaybackResult()
    }

    enum class Notice {
        PREVIEW_CLIP
    }

    enum class FailureReason {
        NO_PERMISSION,
        NO_PLAY_URL,
        UNKNOWN
    }

    data class DownloadInfo(
        val url: String,
        val type: String?,
        val contentLength: Long? = null
    )

    fun parsePlayback(rawResponse: String, originalDurationMs: Long): PlaybackResult {
        val root = runCatching { JSONObject(rawResponse) }.getOrElse {
            NPLogger.w(TAG, "播放地址响应不是 JSON: chars=${rawResponse.length}, error=${it.javaClass.simpleName}")
            return PlaybackResult.Failure(FailureReason.UNKNOWN)
        }

        return when (root.optInt("code", -1)) {
            301 -> PlaybackResult.RequiresLogin
            200 -> {
                val data = extractDataObject(root)
                    ?: return PlaybackResult.Failure(FailureReason.NO_PLAY_URL)
                val url = data.optCleanString("url")
                    ?: return classifyFailure(data)
                val notice = if (isPreviewClip(data, originalDurationMs)) {
                    Notice.PREVIEW_CLIP
                } else {
                    null
                }
                PlaybackResult.Success(
                    url = url,
                    type = data.optCleanString("type"),
                    level = data.optCleanString("level"),
                    bitrateKbps = data.optBitrateKbps(),
                    notice = notice,
                    contentLength = data.optLongOrNull("size")?.takeIf { it > 0L },
                    songId = data.optLongOrNull("id")?.takeIf { it > 0L },
                    durationMs = data.optLongOrNull("time")?.takeIf { it > 0L },
                    contentMd5 = data.optCleanString("md5")
                        ?.takeIf { it.matches(Regex("[a-fA-F0-9]{32}")) }
                        ?.lowercase()
                )
            }

            else -> PlaybackResult.Failure(FailureReason.UNKNOWN)
        }
    }

    fun parseDownloadInfo(rawResponse: String): DownloadInfo? {
        val root = runCatching { JSONObject(rawResponse) }.getOrNull() ?: return null
        if (root.optInt("code", -1) != 200) return null

        val data = extractDataObject(root) ?: return null
        val url = data.optCleanString("url") ?: return null
        return DownloadInfo(
            url = url,
            type = data.optCleanString("type"),
            contentLength = data.optLongOrNull("size")?.takeIf { it > 0L }
        )
    }

    private fun classifyFailure(data: JSONObject): PlaybackResult.Failure {
        val dataCode: Int = data.optInt("code", -1)
        val cannotListenReason: Int? = data.optJSONObject("freeTrialPrivilege")
            ?.optIntOrNull("cannotListenReason")
        val fee: Int = data.optInt("fee", 0)
        // 这里的业务码、付费类型和不可听原因归并成失败类型后就看不到了
        NPLogger.w(
            TAG,
            "接口没有给出播放地址: songId=${data.optLong("id")}, dataCode=$dataCode, fee=$fee, " +
                "cannotListenReason=$cannotListenReason, level=${data.optString("level")}, payed=${data.optInt("payed")}"
        )

        return when {
            dataCode == 404 -> PlaybackResult.Failure(FailureReason.NO_PERMISSION)
            cannotListenReason == 1 || fee > 0 ->
                PlaybackResult.Failure(FailureReason.NO_PERMISSION, requiresPurchase = true)
            else -> PlaybackResult.Failure(FailureReason.NO_PLAY_URL)
        }
    }

    private fun isPreviewClip(data: JSONObject, originalDurationMs: Long): Boolean {
        val previewInfoPresent = data.opt("freeTrialInfo")
            ?.let { it != JSONObject.NULL }
            ?: false
        if (!previewInfoPresent) return false

        // 只要接口明确给出 freeTrialInfo，就直接按试听资源提示
        // originalDurationMs 保留给调用方的结束时长兜底逻辑使用
        return originalDurationMs >= 0L
    }

    private fun extractDataObject(root: JSONObject): JSONObject? {
        val data = root.opt("data")
        return data as? JSONObject
            ?: if (data is JSONArray) {
                data.optJSONObject(0)
            } else {
                null
            }
    }

    private fun JSONObject.optCleanString(key: String): String? {
        val raw = opt(key)
        val value = if (raw == null || raw == JSONObject.NULL) {
            null
        } else if (raw is String) {
            raw.trim()
        } else {
            raw.toString().trim()
        }
        return value?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun JSONObject.optIntOrNull(key: String): Int? {
        val value = opt(key)
        return if (value == null || value == JSONObject.NULL) {
            null
        } else if (value is Number) {
            value.toInt()
        } else if (value is String) {
            value.toIntOrNull()
        } else {
            null
        }
    }

    private fun JSONObject.optLongOrNull(key: String): Long? {
        val value = opt(key)
        return if (value == null || value == JSONObject.NULL) {
            null
        } else if (value is Number) {
            value.toLong()
        } else if (value is String) {
            value.toLongOrNull()
        } else {
            null
        }
    }

    private fun JSONObject.optBitrateKbps(): Int? {
        val raw = sequenceOf("br", "bitrate", "bitrateKbps")
            .mapNotNull { key -> optLongOrNull(key) }
            .firstOrNull { it > 0L }
            ?: return null
        val bitrateKbps = if (raw >= 10_000L) raw / 1_000L else raw
        return bitrateKbps.toInt().takeIf { it > 0 }
    }
}
