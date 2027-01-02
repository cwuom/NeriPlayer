package moe.ouom.neriplayer.core.startup.logging

import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.common.logging.NPLogger

private const val TAG = "Settings"

/** 取值来自固定选项的字符串设置；目录名、地址、模板和自由输入不在其中，只记长度 */
private val OPTION_SETTINGS = setOf(
    "app_update_channel",
    "audio_quality", "youtube_audio_quality", "bili_audio_quality",
    "mobile_data_netease_audio_quality", "mobile_data_youtube_audio_quality", "mobile_data_bili_audio_quality",
    "mobile_data_downgrade_quality",
    "download_netease_audio_quality", "download_youtube_audio_quality", "download_bili_audio_quality",
    "youtube_content_language", "youtube_content_country", "youtube_playlist_suggestion_source", "youtube_playback_source",
    "default_lyric_source", "bili_cc_subtitle_language", "bluetooth_metadata_mode",
    "floating_lyrics_render_style", "floating_lyrics_alignment", "floating_lyrics_long_line_mode",
    "advanced_blur_quality", "default_start_destination", "favorite_target", "favorite_heart_color", "favorite_heart_source",
    "playback_equalizer_preset",
    "usb_exclusive_sample_rate_mode", "usb_exclusive_bit_depth_mode", "usb_exclusive_buffer_profile",
    "usb_exclusive_unsupported_format_policy",
    "ui_style", "theme_palette_style", "theme_color_spec"
)

/** 设置分散在上百处写入，对比前后快照才能一处覆盖：先留完整现状，之后只记变化 */
internal suspend fun logSettings(settings: Flow<Preferences>) {
    var previous: Map<String, Any>? = null
    settings.collect { preferences ->
        val current = preferences.asMap().entries.associate { (key, value) -> key.name to value }
        val last = previous
        if (last == null) {
            NPLogger.i(TAG, "Saved settings: ${current.toSortedMap().map { (name, value) -> "$name=${describeSetting(name, value)}" }}")
        } else {
            (last.keys + current.keys).filter { last[it] != current[it] }.sorted().forEach { name ->
                NPLogger.i(TAG, "Setting changed: $name: ${describeSetting(name, last[name])} -> ${describeSetting(name, current[name])}")
            }
        }
        previous = current
    }
}

internal fun describeSetting(name: String, value: Any?): String = when (value) {
    null -> "default"
    is Boolean, is Number -> value.toString()
    is String -> if (name in OPTION_SETTINGS) value else "text(${value.length})"
    is Collection<*> -> "set(${value.size})"
    else -> value.javaClass.simpleName
}
