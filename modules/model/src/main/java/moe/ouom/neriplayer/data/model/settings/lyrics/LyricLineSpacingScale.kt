package moe.ouom.neriplayer.data.model.settings.lyrics

const val DEFAULT_LYRIC_LINE_SPACING_SCALE = 1.0f
const val MIN_LYRIC_LINE_SPACING_SCALE = 0.5f
const val MAX_LYRIC_LINE_SPACING_SCALE = 2.0f

fun normalizeLyricLineSpacingScale(scale: Float): Float =
    if (scale.isFinite()) {
        scale.coerceIn(MIN_LYRIC_LINE_SPACING_SCALE, MAX_LYRIC_LINE_SPACING_SCALE)
    } else {
        DEFAULT_LYRIC_LINE_SPACING_SCALE
    }
