package moe.ouom.neriplayer.core.player.lan.timing

internal data class LanPrerollMediaStart(val originMs: Double, val firstMusicMs: Double)

internal class LanPrerollMediaAnchor private constructor(val requestedUs: Long, val firstPcmUs: Long) {
    fun atOrigin(originMs: Double, nowMs: Double): LanPrerollMediaStart? {
        // 媒体缺口只移动首 PCM 边界，不能替迟到的共同起点补足提前量
        if (!originMs.isFinite() || !nowMs.isFinite()) return null
        val firstMusicMs = originMs + (firstPcmUs - requestedUs) / 1000.0
        if (!firstMusicMs.isFinite() || minOf(originMs, firstMusicMs) - nowMs < 100) return null
        return LanPrerollMediaStart(originMs, firstMusicMs)
    }

    fun schedule(serverDeadlineMs: Double, offsetMs: Double, nudgeMs: Int, nowMs: Double): LanPrerollMediaStart? {
        if (!serverDeadlineMs.isFinite() || !offsetMs.isFinite()) return null
        return atOrigin(serverDeadlineMs - offsetMs - nudgeMs, nowMs)
    }

    companion object {
        /** 开头带空白的文件，第一块声音会落在请求位置之前一点；HE-AAC 最多约 96 毫秒 */
        const val MAX_EARLY_US = 150_000L

        fun create(requestedUs: Long, firstPcmUs: Long?): LanPrerollMediaAnchor? {
            if (requestedUs < 0 || firstPcmUs == null || firstPcmUs < requestedUs - MAX_EARLY_US) return null
            return LanPrerollMediaAnchor(requestedUs, firstPcmUs)
        }
    }
}
