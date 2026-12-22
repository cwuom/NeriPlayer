package moe.ouom.neriplayer.ui.settings

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf

/** The settings row a search result points at: it scrolls into view and flashes once per [pulse]. */
@Immutable
internal data class SettingsHighlight(
    val targetId: String? = null,
    val pulse: Int = 0,
    val onFinished: () -> Unit = {}
) {
    fun isOn(target: String): Boolean = pulse > 0 && target == targetId
}

/** Read by the rows themselves, so pages and cards do not have to pass it along. */
internal val LocalSettingsHighlight = compositionLocalOf { SettingsHighlight() }
