package moe.ouom.neriplayer.core.update

import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel

internal object AppUpdatePolicy {
    const val AUTOMATIC_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    /** 只有正式版通道会在启动时自动检查；时钟回拨时视为已过期 */
    fun shouldCheckAutomatically(
        enabled: Boolean,
        channel: AppUpdateChannel,
        lastCheckAt: Long,
        now: Long
    ): Boolean = enabled && channel == AppUpdateChannel.Release &&
        (now - lastCheckAt !in 0 until AUTOMATIC_CHECK_INTERVAL_MS)

    fun shouldPrompt(candidate: AppUpdateCandidate, skippedBuildUuid: String?): Boolean =
        candidate.channel == AppUpdateChannel.Release && candidate.buildUuid != skippedBuildUuid
}
