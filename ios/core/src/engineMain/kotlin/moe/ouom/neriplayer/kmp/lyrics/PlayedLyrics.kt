package moe.ouom.neriplayer.kmp.lyrics

import java.io.IOException
import moe.ouom.neriplayer.data.local.lyrics.PLAYED_LYRIC_KEY
import moe.ouom.neriplayer.data.local.lyrics.SavedLyric
import moe.ouom.neriplayer.data.local.lyrics.SavedLyrics
import moe.ouom.neriplayer.data.local.lyrics.storedLyric
import moe.ouom.neriplayer.data.local.lyrics.storedTranslation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.net.NeriException

/** 播放时取过、存在 `lyrics_cache` 里的歌词。[version] 每存一份或清空一次就变 */
internal class PlayedLyrics(private val database: Database, private val version: () -> Long) : SavedLyrics {
    override suspend fun revision(): Long = version()

    /** 换过歌词来源的歌会存着好几份，用最后存的那份 */
    override suspend fun all(): List<SavedLyric>? = reading {
        query("SELECT song_key, saved_at FROM lyrics_cache ORDER BY saved_at DESC") { it.getText(0) to it.getLong(1) }
    }?.distinctBy { (row, _) -> songKeyOfCachedLyrics(row) }?.map { (row, savedAt) ->
        SavedLyric(PLAYED_LYRIC_KEY + songKeyOfCachedLyrics(row), savedAt) {
            reading { tracksOf(row) } ?: throw IOException("The lyrics of $row could not be read")
        }
    }

    override suspend fun tracksFor(song: SongItem, key: String): List<List<String>> {
        val songKey = key.removePrefix(PLAYED_LYRIC_KEY)
        val tracks = reading { newestRowOf(songKey)?.let { tracksOf(it) } } ?: return emptyList()
        return tracks.filterIndexed { place, _ -> if (place == TRANSLATION) song.storedTranslation() == null else song.storedLyric() == null }
    }

    private suspend fun <T> reading(read: Database.Session.() -> T): T? = try {
        database.use(read)
    } catch (_: NeriException) {
        null
    }

    /** 竖线后面是找歌词时的各项偏好，歌曲标识里也可能有竖线，所以还要再认一次 */
    private fun Database.Session.newestRowOf(songKey: String): String? =
        query("SELECT song_key, saved_at FROM lyrics_cache WHERE song_key > ? AND song_key < ?", "$songKey|", "$songKey}") { it.getText(0) to it.getLong(1) }
            .filter { (row, _) -> songKeyOfCachedLyrics(row) == songKey }.maxByOrNull { it.second }?.first

    /** 原文和译文各一份。逐字的那些时间不用解开，只取文字快得多；内容坏掉的当作没有歌词 */
    private fun Database.Session.tracksOf(row: String): List<List<String>> {
        val lines = query(
            "SELECT json_extract(line.value, '$.text'), json_extract(line.value, '$.translation') " +
                "FROM lyrics_cache saved, json_each(saved.payload, '$.lines') line WHERE saved.song_key = ? AND json_valid(saved.payload)",
            row
        ) { line -> (if (line.isNull(0)) "" else line.getText(0)) to (if (line.isNull(1)) "" else line.getText(1)) }
        return listOf(lines.map { it.first }.filter(String::isNotBlank), lines.map { it.second }.filter(String::isNotBlank))
    }

    private companion object { const val TRANSLATION = 1 }
}
