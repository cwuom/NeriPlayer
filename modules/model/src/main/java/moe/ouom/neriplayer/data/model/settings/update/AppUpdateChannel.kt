package moe.ouom.neriplayer.data.model.settings.update

/**
 * Which published builds the in-app updater follows.
 * Only [Release] is checked automatically at launch; the other channels are opt-in previews.
 */
enum class AppUpdateChannel(val storageValue: String) {
    Release("release"),
    Nightly("nightly"),
    Ci("ci");

    val isPreview: Boolean get() = this != Release

    companion object {
        const val DEFAULT_STORAGE_VALUE = "release"

        fun fromStorage(value: String?): AppUpdateChannel =
            entries.firstOrNull { it.storageValue == value } ?: Release
    }
}
