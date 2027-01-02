package moe.ouom.neriplayer.util.search

import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.common.search.SongSearchBias

import android.content.Context
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName

fun SongItem.playlistSearchValues(context: Context): List<Any?> {
    return buildList {
        add(SearchTextMatcher.value(displayName(), SongSearchBias.TITLE))
        add(SearchTextMatcher.value(name, SongSearchBias.TITLE_VARIANT))
        add(SearchTextMatcher.value(customName, SongSearchBias.TITLE_VARIANT))
        subtitle?.let { add(SearchTextMatcher.value(it, SongSearchBias.TITLE_VARIANT)) }
        add(SearchTextMatcher.value(displayArtist(), SongSearchBias.ARTIST))
        add(SearchTextMatcher.value(artist, SongSearchBias.ARTIST_VARIANT))
        add(SearchTextMatcher.value(customArtist, SongSearchBias.ARTIST_VARIANT))
        add(SearchTextMatcher.value(displayAlbum(context), SongSearchBias.ALBUM))
        add(SearchTextMatcher.value(album, SongSearchBias.ALBUM_VARIANT))
        add(SearchTextMatcher.value(originalName, SongSearchBias.ORIGINAL_TITLE))
        add(SearchTextMatcher.value(originalArtist, SongSearchBias.ORIGINAL_ARTIST))
        add(SearchTextMatcher.value(localFileName, SongSearchBias.FILE_NAME))
        add(SearchTextMatcher.value(localFilePath, SongSearchBias.FILE_PATH))
        add(SearchTextMatcher.value(channelId, SongSearchBias.IDENTIFIER))
        add(SearchTextMatcher.value(audioId, SongSearchBias.IDENTIFIER))
        add(SearchTextMatcher.value(subAudioId, SongSearchBias.IDENTIFIER))
        neteaseArtists
            ?.map { artistSummary -> SearchTextMatcher.value(artistSummary.name, SongSearchBias.ARTIST) }
            ?.let { addAll(it) }
    }
}

fun SongItem.searchValues(): List<Any?> {
    return buildList {
        add(SearchTextMatcher.value(displayName(), SongSearchBias.TITLE))
        add(SearchTextMatcher.value(name, SongSearchBias.TITLE_VARIANT))
        add(SearchTextMatcher.value(customName, SongSearchBias.TITLE_VARIANT))
        subtitle?.let { add(SearchTextMatcher.value(it, SongSearchBias.TITLE_VARIANT)) }
        add(SearchTextMatcher.value(displayArtist(), SongSearchBias.ARTIST))
        add(SearchTextMatcher.value(artist, SongSearchBias.ARTIST_VARIANT))
        add(SearchTextMatcher.value(customArtist, SongSearchBias.ARTIST_VARIANT))
        add(SearchTextMatcher.value(album, SongSearchBias.ALBUM))
        add(SearchTextMatcher.value(originalName, SongSearchBias.ORIGINAL_TITLE))
        add(SearchTextMatcher.value(originalArtist, SongSearchBias.ORIGINAL_ARTIST))
        add(SearchTextMatcher.value(localFileName, SongSearchBias.FILE_NAME))
        add(SearchTextMatcher.value(localFilePath, SongSearchBias.FILE_PATH))
        add(SearchTextMatcher.value(channelId, SongSearchBias.IDENTIFIER))
        add(SearchTextMatcher.value(audioId, SongSearchBias.IDENTIFIER))
        add(SearchTextMatcher.value(subAudioId, SongSearchBias.IDENTIFIER))
        neteaseArtists
            ?.map { artistSummary -> SearchTextMatcher.value(artistSummary.name, SongSearchBias.ARTIST) }
            ?.let { addAll(it) }
    }
}
