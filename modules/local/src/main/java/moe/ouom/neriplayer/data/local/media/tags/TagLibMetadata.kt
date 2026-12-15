package moe.ouom.neriplayer.data.local.media.tags

internal data class TagLibMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val composer: String? = null,
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val durationMs: Long? = null,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val channelCount: Int? = null,
    val lyrics: String? = null,
    val translatedLyrics: String? = null,
    val romanizedLyrics: String? = null,
    val coverBytes: ByteArray? = null,
    val sourceStableKey: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TagLibMetadata) return false
        return comparableFields() == other.comparableFields() && coverBytes.contentEquals(other.coverBytes)
    }

    override fun hashCode(): Int = 31 * comparableFields().hashCode() + coverBytes.contentHashCode()

    private fun comparableFields(): List<Any?> = listOf(
        title,
        artist,
        album,
        albumArtist,
        composer,
        genre,
        year,
        trackNumber,
        discNumber,
        durationMs,
        bitrateKbps,
        sampleRateHz,
        channelCount,
        lyrics,
        translatedLyrics,
        romanizedLyrics,
        sourceStableKey
    )
}
