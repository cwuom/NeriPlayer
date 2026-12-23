package moe.ouom.neriplayer.data.model.settings.lyrics

const val DEFAULT_FLOATING_LYRICS_SIDE_ISLAND_POSITION_Y = 0.22f

data class FloatingLyricsSideIsland(
    val enabled: Boolean = false,
    val onRightEdge: Boolean = true,
    val positionY: Float = DEFAULT_FLOATING_LYRICS_SIDE_ISLAND_POSITION_Y,
    val collapsed: Boolean = false
) {
    fun normalized(): FloatingLyricsSideIsland = copy(
        positionY = if (positionY.isFinite()) {
            normalizeFloatingLyricsPosition(positionY)
        } else {
            DEFAULT_FLOATING_LYRICS_SIDE_ISLAND_POSITION_Y
        }
    )
}
