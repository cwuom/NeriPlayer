package moe.ouom.neriplayer.data.settings.lyrics

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import moe.ouom.neriplayer.data.settings.SettingsKeys

internal fun Preferences.toFloatingLyricsSideIsland(): FloatingLyricsSideIsland {
    val defaults = FloatingLyricsSideIsland()
    return FloatingLyricsSideIsland(
        enabled = this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_ENABLED] ?: defaults.enabled,
        onRightEdge = this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_ON_RIGHT_EDGE] ?: defaults.onRightEdge,
        positionY = this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_POSITION_Y] ?: defaults.positionY,
        collapsed = this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_COLLAPSED] ?: defaults.collapsed
    )
}

internal fun MutablePreferences.putFloatingLyricsSideIsland(sideIsland: FloatingLyricsSideIsland) {
    this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_ENABLED] = sideIsland.enabled
    this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_ON_RIGHT_EDGE] = sideIsland.onRightEdge
    this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_POSITION_Y] = sideIsland.positionY
    this[SettingsKeys.FLOATING_LYRICS_SIDE_ISLAND_COLLAPSED] = sideIsland.collapsed
}
