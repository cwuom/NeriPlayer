package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

internal const val EXTERNAL_BLUETOOTH_LYRIC_STALE_GRACE_MS = 1_500L

// 负偏移可以让第一行在播放开始后才出现
internal fun externalLyricTimeMs(positionMs: Long, offsetMs: Long): Long =
    positionMs.saturatingAdd(offsetMs)

internal fun lastStartedLyricIndex(lyrics: List<LyricEntry>, targetTimeMs: Long): Int {
    var low = 0
    var high = lyrics.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (lyrics[mid].startTimeMs <= targetTimeMs) low = mid + 1 else high = mid
    }
    return low - 1
}

internal fun findCurrentExternalBluetoothLyricIndex(
    lyrics: List<LyricEntry>,
    currentTimeMs: Long
): Int {
    val result = lastStartedLyricIndex(lyrics, currentTimeMs)
    if (result < 0) return result

    val line = lyrics[result]
    val activeUntilMs = line.endTimeMs
        .coerceAtLeast(line.startTimeMs)
        .saturatingAdd(EXTERNAL_BLUETOOTH_LYRIC_STALE_GRACE_MS)
    return result.takeIf { currentTimeMs <= activeUntilMs } ?: -1
}

private fun Long.saturatingAdd(value: Long): Long = when {
    value > 0L && this > Long.MAX_VALUE - value -> Long.MAX_VALUE
    value < 0L && this < Long.MIN_VALUE - value -> Long.MIN_VALUE
    else -> this + value
}
