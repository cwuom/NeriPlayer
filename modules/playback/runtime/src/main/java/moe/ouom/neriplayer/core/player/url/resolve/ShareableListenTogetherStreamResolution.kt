@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

internal data class ShareableListenTogetherStreamResolution(
    val streamUrls: List<String>,
    val isPreviewOnly: Boolean
)
