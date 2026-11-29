package moe.ouom.neriplayer.data.settings.playback

import moe.ouom.neriplayer.data.model.playback.normalizePlaybackLoudnessMaxBoostDb
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackLoudnessSourceOffsetDb

object PlaybackLoudnessMaxBoostPreference {
    fun normalize(db: Int): Int = normalizePlaybackLoudnessMaxBoostDb(db)
}

object PlaybackLoudnessSourceOffsetPreference {
    fun normalize(db: Int): Int = normalizePlaybackLoudnessSourceOffsetDb(db)
}
