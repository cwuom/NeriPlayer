package moe.ouom.neriplayer.data.model.playback

data class AudioDevice(
    val name: String,
    val type: Int,
    val portId: Int? = null
)
