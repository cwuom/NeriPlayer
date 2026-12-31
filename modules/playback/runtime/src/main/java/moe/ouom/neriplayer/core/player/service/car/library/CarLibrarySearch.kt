package moe.ouom.neriplayer.core.player.service.car.library

import moe.ouom.neriplayer.common.search.SearchTextQuery
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import java.util.Locale

internal object CarLibrarySearch {
    private const val MAX_QUERY_LENGTH = 120
    private val whitespace = Regex("\\s+")

    fun normalize(query: String): String? {
        if (query.length > MAX_QUERY_LENGTH) return null
        return query.trim().replace(whitespace, " ").takeIf(String::isNotBlank)
    }

    fun matchingSongs(songs: List<SongItem>, query: String): List<SongItem> {
        val terms = query.lowercase(Locale.ROOT).split(' ').map { it to SearchTextQuery(it) }
        return songs.filter { song ->
            val text = listOfNotNull(song.displayName(), song.displayArtist(), song.album, song.name, song.artist)
                .joinToString(" ").lowercase(Locale.ROOT)
            val titles = listOf(song.displayName(), song.name, song.subtitle)
            terms.all { (term, titleQuery) -> term in text || titles.any(titleQuery::matches) }
        }
    }
}
