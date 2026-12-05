package moe.ouom.neriplayer.core.player.lan.timing

internal data class LanPrerollMediaStart(val originMs: Double, val firstMusicMs: Double)

internal class LanPrerollMediaAnchor private constructor(val requestedUs: Long, val firstPcmUs: Long) {
    fun atOrigin(originMs: Double, nowMs: Double): LanPrerollMediaStart? {
        // 媒体缺口只移动首 PCM 边界，不能替迟到的共同起点补足提前量
        if (!originMs.isFinite() || !nowMs.isFinite() || originMs - nowMs < 100) return null
        val firstMusicMs = originMs + (firstPcmUs - requestedUs) / 1000.0
        if (!firstMusicMs.isFinite()) return null
        return LanPrerollMediaStart(originMs, firstMusicMs)
    }

    fun schedule(serverDeadlineMs: Double, offsetMs: Double, nudgeMs: Int, nowMs: Double): LanPrerollMediaStart? {
        if (!serverDeadlineMs.isFinite() || !offsetMs.isFinite()) return null
        return atOrigin(serverDeadlineMs - offsetMs - nudgeMs, nowMs)
    }

    companion object {
        fun create(requestedUs: Long, firstPcmUs: Long?): LanPrerollMediaAnchor? {
            if (requestedUs < 0 || firstPcmUs == null || firstPcmUs < requestedUs) return null
            return LanPrerollMediaAnchor(requestedUs, firstPcmUs)
        }
    }
}
