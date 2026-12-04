package moe.ouom.neriplayer.core.download

data class DownloadedLyricsBundle(
    val lyric: String?,
    val translatedLyric: String?,
    val romanizedLyric: String?,
    val hasOriginalSidecar: Boolean = false,
    val hasTranslatedSidecar: Boolean = false,
    val hasRomanizedSidecar: Boolean = false
)

internal enum class LyricKind {
    ORIGINAL,
    TRANSLATED,
    ROMANIZED
}
