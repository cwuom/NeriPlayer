package moe.ouom.neriplayer.data.settings.playback

import moe.ouom.neriplayer.data.model.insight.InsightSource

const val DEFAULT_TRACK_INSIGHT_SOURCE = "netease"

/** 高潮与情绪来源的持久化口径；无法识别的旧值回到默认来源。 */
object TrackInsightSourcePolicy {
    fun normalize(value: String): String = fromStorage(value).storageKey

    fun fromStorage(value: String?): InsightSource =
        InsightSource.fromStorageKey(value?.trim()?.lowercase()) ?: InsightSource.Netease
}
