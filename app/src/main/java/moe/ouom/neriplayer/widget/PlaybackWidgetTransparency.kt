package moe.ouom.neriplayer.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.TextAppearanceSpan
import android.view.View
import android.widget.RemoteViews
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState

internal fun applyTransparentPlaybackWidgetStyle(
    context: Context,
    views: RemoteViews,
    state: PlaybackWidgetState,
    compact: Boolean,
    hasProgress: Boolean,
) {
    listOf(R.id.widget_theme_background, R.id.widget_fallback_background, R.id.widget_play_pause_background)
        .forEach { views.setViewVisibility(it, View.GONE) }
    if (compact) {
        views.setViewVisibility(R.id.widget_album_shell, View.GONE)
        views.setViewVisibility(R.id.widget_album_scrim, View.GONE)
    }
    val labels = buildList {
        add(R.id.widget_title to state.title)
        add(R.id.widget_subtitle to state.subtitle)
        add(R.id.widget_status to state.status)
        if (hasProgress) add(R.id.widget_duration to state.durationText)
    }
    labels.forEach { (id, text) ->
        views.setTextColor(id, Color.WHITE)
        // a framework span preserves the shadow when RemoteViews crosses into the launcher
        views.setTextViewText(id, SpannableString(text).apply {
            if (isNotEmpty()) {
                setSpan(TextAppearanceSpan(context, R.style.PlaybackWidgetTransparentText),
                    0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        })
    }
    val controls = buildList {
        addAll(listOf(R.id.widget_previous, R.id.widget_play_pause, R.id.widget_next))
        if (hasProgress) addAll(listOf(R.id.widget_favorite, R.id.widget_floating_lyrics))
    }
    controls.forEach { views.setInt(it, "setColorFilter", Color.WHITE) }
    if (hasProgress) {
        views.setTextColor(R.id.widget_elapsed, Color.WHITE)
        if (usesResponsivePlaybackWidgetRemoteViews()) {
            views.setColorStateList(R.id.widget_progress, "setProgressTintList", ColorStateList.valueOf(Color.WHITE))
            views.setColorStateList(R.id.widget_progress, "setProgressBackgroundTintList",
                ColorStateList.valueOf(0x66FFFFFF))
        } else if (PlaybackWidgetHostCompat.usesBasicViews) {
            views.setInt(R.id.widget_progress, "setColorFilter", Color.WHITE)
            views.setInt(R.id.widget_progress, "setBackgroundResource", R.drawable.widget_progress_track_transparent)
        }
    }
}
