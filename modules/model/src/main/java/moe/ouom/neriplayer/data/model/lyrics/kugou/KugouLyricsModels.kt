package moe.ouom.neriplayer.data.model.lyrics.kugou

data class KugouSongSearchResult(
    val id: String,
    val hash: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long,
    val audioId: String? = null,
    val albumId: String? = null,
    val coverUrl: String? = null,
    /** 高音质是另外的文件：320k 和无损各自的 hash，没有时为空 */
    val highQualityHash: String? = null,
    val losslessHash: String? = null
)

data class KugouLyricCandidate(
    val id: String,
    val accessKey: String,
    val durationMs: Long,
    val score: Int
)

data class KugouLyricsPayload(
    val lyrics: String,
    val translatedLyrics: String? = null
)
