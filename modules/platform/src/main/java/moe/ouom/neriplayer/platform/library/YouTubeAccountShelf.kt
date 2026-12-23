package moe.ouom.neriplayer.platform.library

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient

private const val PLATFORM = "YouTube Music"

/** 收藏的歌单和自己的混在同一份名单里，由 [YouTubeAccountLibrary.playlists] 给出 */
fun youTubeAccountShelf(client: YouTubeMusicClient): AccountShelf = YouTubeShelfReader(client).shelf

private class YouTubeShelfReader(private val client: YouTubeMusicClient) {
    val shelf = AccountShelf(
        collections = mapOf(AccountShelf.ARTISTS to ::followedArtists, AccountShelf.RECOMMENDED to ::recommendedPlaylists),
        tracks = emptyMap(),
        contents = emptyMap(),
        song = ::song,
        lyrics = ::lyrics
    )

    private suspend fun followedArtists(): List<AccountCollection> = ask {
        client.getFollowedArtists().map { AccountCollection(it.browseId, it.title, coverUrl = it.coverUrl.ifBlank { null }) }
    }

    /** 应用的首页只放得下二十几个，这里要的是读到的全部 */
    private suspend fun recommendedPlaylists(): List<AccountCollection> = ask {
        client.getHomePlaylistRecommendations(limit = Int.MAX_VALUE).map {
            AccountCollection(
                id = it.playlistId.ifBlank { it.browseId.removePrefix("VL") },
                title = it.title, creator = it.subtitle, songCount = it.trackCount, coverUrl = it.coverUrl.ifBlank { null }
            )
        }
    }

    /** 这个接口不给时长 */
    private suspend fun song(id: String): SongItem? = ask {
        client.getVideoMetadata(id)?.let { youTubeSong(id, it.title, it.authorName, "", 0L, it.thumbnailUrl) }
    }

    private suspend fun lyrics(id: String): AccountLyrics? = ask {
        client.getLyrics(id)?.lyrics?.takeIf(String::isNotBlank)?.let { AccountLyrics(it) }
    }

    private suspend fun <T> ask(request: suspend () -> T): T = shelfRequest(PLATFORM, { client.signedIn }, request)
}
