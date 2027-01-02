package moe.ouom.neriplayer.data.model.history

import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel

data class PlayedEntry(
    val id: Long,
    val name: String,
    val artist: String,
    val album: String,
    val albumId: Long = 0L,
    val durationMs: Long,
    val resumePositionMs: Long = 0L,
    val coverUrl: String?,
    val mediaUri: String? = null,
    val matchedLyric: String? = null,
    val matchedTranslatedLyric: String? = null,
    val customCoverUrl: String? = null,
    val customName: String? = null,
    val customArtist: String? = null,
    val originalName: String? = null,
    val originalArtist: String? = null,
    val originalCoverUrl: String? = null,
    val originalLyric: String? = null,
    val originalTranslatedLyric: String? = null,
    val localFileName: String? = null,
    val localFilePath: String? = null,
    val channelId: String? = null,
    val audioId: String? = null,
    val subAudioId: String? = null,
    val sourceStableKey: String? = null,
    val playedAt: Long,
    val matchedRomanizedLyric: String? = null,
    val originalRomanizedLyric: String? = null,
    val matchedLyricSource: moe.ouom.neriplayer.data.model.music.MusicPlatform? = null,
    val matchedSongId: String? = null,
    val userLyricOffsetMs: Long = 0L,
    val lyricSyncRevision: Long = 0L,
    val lyricSyncEdited: Boolean? = null,
    val explicitLocalSourceReference: String? = null,
    val modInfo: ModSongInfo? = null,
    val youtubeContentLabel: YouTubeContentLabel? = null,
    val subtitle: String? = null
)
