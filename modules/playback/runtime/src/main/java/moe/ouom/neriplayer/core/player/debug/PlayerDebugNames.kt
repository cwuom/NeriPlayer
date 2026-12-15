package moe.ouom.neriplayer.core.player.debug

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.player.debug/PlayerDebugNames
 * Updated: 2026/3/23
 */

import android.os.Looper
import androidx.media3.common.Player

// keep the deprecated Media3 value without compiling a deprecated reference
private const val LEGACY_UNSUITABLE_AUDIO_ROUTE_REASON = 2

internal fun playbackStateName(state: Int): String {
    return when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN($state)"
    }
}

internal fun playWhenReadyChangeReasonName(reason: Int): String {
    return when (reason) {
        Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "USER_REQUEST"
        Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
        Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "AUDIO_BECOMING_NOISY"
        Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "REMOTE"
        Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "END_OF_MEDIA_ITEM"
        Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "SUPPRESSED_TOO_LONG"
        else -> "UNKNOWN($reason)"
    }
}

internal fun playbackSuppressionReasonName(reason: Int): String {
    return when (reason) {
        Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "NONE"
        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS ->
            "TRANSIENT_AUDIO_FOCUS_LOSS"
        LEGACY_UNSUITABLE_AUDIO_ROUTE_REASON ->
            "UNSUITABLE_AUDIO_ROUTE"
        Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT ->
            "UNSUITABLE_AUDIO_OUTPUT"
        Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING -> "SCRUBBING"
        else -> "UNKNOWN($reason)"
    }
}

internal fun debugStackHint(
    skipFrames: Int = 2,
    maxFrames: Int = 6,
    forwardingFrames: Int = 0
): String {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        return "main"
    }
    return Throwable().stackTrace
        .drop(skipFrames)
        .drop(forwardingFrames)
        .take(maxFrames)
        .joinToString(" <- ") { frame -> "${frame.fileName}:${frame.lineNumber}" }
}
