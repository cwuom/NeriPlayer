package moe.ouom.neriplayer.data.sync.merge.song

import kotlin.math.sign
import kotlin.random.Random
import moe.ouom.neriplayer.data.model.sync.SyncSong
import org.junit.Assert.assertEquals
import org.junit.Test

/** 已发布的版本按拼接后的文本裁决，新顺序必须逐对相同，否则两台设备会各选各的歌词 */
class SyncPayloadOrderTest {
    private fun lyricKey(song: SyncSong): String = listOf(
        song.matchedLyric, song.matchedTranslatedLyric, song.matchedRomanizedLyric,
        song.originalLyric, song.originalTranslatedLyric, song.originalRomanizedLyric,
        song.matchedLyricSource, song.matchedSongId
    ).joinToString("") { value -> "${value?.length ?: -1}:${value.orEmpty()}" }

    private fun songKey(song: SyncSong): String = listOf(
        song.id.toString(), song.name, song.artist, song.album, song.albumId.toString(), song.durationMs.toString(),
        song.coverUrl, song.mediaUri, song.addedAt.toString(), song.matchedLyric, song.matchedTranslatedLyric,
        song.matchedLyricSource, song.matchedSongId, song.userLyricOffsetMs.toString(), song.customCoverUrl,
        song.customName, song.customArtist, song.originalName, song.originalArtist, song.originalCoverUrl,
        song.originalLyric, song.originalTranslatedLyric, song.channelId, song.audioId, song.subAudioId,
        song.playlistContextId, song.syncMetadataVersion.toString(), song.lyricSyncRevision.toString(),
        song.lyricSyncEdited?.toString(), song.matchedRomanizedLyric
    ).joinToString("") { value -> "${value.orEmpty().length}:${value.orEmpty()}" }

    @Test fun `field order equals the order of the joined text`() {
        val random = Random(11)
        val texts = listOf(null, "", "a", "b", "词", "词语", "1:", "a".repeat(9), "a".repeat(10), "b".repeat(10), "a".repeat(99), "a".repeat(100), "😀")
        fun text() = texts.random(random)
        // 大多数字段相同，比较才会走到后面的字段
        fun rare(value: String? = null) = if (random.nextInt(8) == 0) text() else value
        fun number() = listOf(0L, 0L, 0L, 5L, -5L, 12L).random(random)
        val songs = List(400) {
            SyncSong(id = number() / 5, name = rare("n").orEmpty(), artist = rare().orEmpty(), album = rare().orEmpty(), albumId = number() / 5,
                durationMs = number() / 5, coverUrl = rare(), mediaUri = rare(), addedAt = number() / 5, matchedLyric = rare("a"),
                matchedTranslatedLyric = rare(), matchedRomanizedLyric = rare(), matchedLyricSource = rare(), matchedSongId = rare(),
                userLyricOffsetMs = number() / 5, customCoverUrl = rare(), customName = rare(), customArtist = rare(), originalName = rare(),
                originalArtist = rare(), originalCoverUrl = rare(), originalLyric = rare(), originalTranslatedLyric = rare(),
                originalRomanizedLyric = rare(), channelId = rare(), audioId = rare(), subAudioId = rare(), playlistContextId = rare(),
                syncMetadataVersion = random.nextInt(2), lyricSyncRevision = number() / 5, lyricSyncEdited = listOf(null, true, false).random(random))
        }
        for (left in songs) for (right in songs) {
            assertEquals(lyricKey(left).compareTo(lyricKey(right)).sign, SyncPayloadOrder.lyrics.compare(left, right).sign)
            assertEquals(songKey(left).compareTo(songKey(right)).sign, SyncPayloadOrder.songs.compare(left, right).sign)
        }
    }
}
