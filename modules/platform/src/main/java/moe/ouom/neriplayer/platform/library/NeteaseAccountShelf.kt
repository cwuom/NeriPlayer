package moe.ouom.neriplayer.platform.library

import moe.ouom.neriplayer.common.json.mapObjectsNotNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseFollowedArtist
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseCloudPage
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseFollowedArtists
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetails
import moe.ouom.neriplayer.platform.playlistimport.source.parseNeteaseImportAlbum
import org.json.JSONArray
import org.json.JSONObject

private const val PLATFORM = "NetEase"
private const val PLAYLIST_PAGE = 1000
private const val ALBUM_PAGE = 100
private const val ARTIST_PAGE = 50
private const val CLOUD_PAGE = 200

fun neteaseAccountShelf(client: NeteaseClient): AccountShelf = NeteaseShelfReader(client).shelf

private class NeteaseShelfReader(private val client: NeteaseClient) {
    val shelf = AccountShelf(
        collections = mapOf(
            AccountShelf.PLAYLISTS to ::savedPlaylists,
            AccountShelf.ALBUMS to ::savedAlbums,
            AccountShelf.ARTISTS to ::followedArtists,
            AccountShelf.RECOMMENDED to ::recommendedPlaylists
        ),
        tracks = mapOf(AccountShelf.DAILY to ::dailySongs, AccountShelf.CLOUD to ::cloudSongs),
        contents = mapOf(AccountShelf.ALBUMS to ::albumSongs),
        song = ::song,
        lyrics = ::lyrics
    )

    /** 接口把自己建的和收藏的放在一起，翻完页再挑出别人的 */
    private suspend fun savedPlaylists(): List<AccountCollection> = ask {
        val account = client.getCurrentUserId()
        everyPage(PLATFORM, { it.optLong("id") }) { offset ->
            val page = answer(client.getUserPlaylists(account, offset, PLAYLIST_PAGE))
            val rows = page.optJSONArray("playlist") ?: throw ShelfException("$PLATFORM sent no list of playlists")
            ShelfPage(rows.mapObjectsNotNull { it }, rows.length(), last = !page.optBoolean("more"))
        }.filter { it.optJSONObject("creator")?.optLong("userId") != account }.mapNotNull { it.asPlaylist("coverImgUrl") }
    }

    /** 接口不说还有没有下一页，读到空的一页为止 */
    private suspend fun savedAlbums(): List<AccountCollection> = ask {
        everyPage(PLATFORM, AccountCollection::id) { offset ->
            val rows = answer(client.getUserStaredAlbums(0L, offset, ALBUM_PAGE)).optJSONArray("playlist") ?: JSONArray()
            ShelfPage(rows.mapObjectsNotNull { it.asAlbum() }, rows.length(), last = rows.length() == 0)
        }
    }

    private suspend fun followedArtists(): List<AccountCollection> = ask {
        everyPage(PLATFORM, NeteaseFollowedArtist::id) { offset ->
            val page = parseNeteaseFollowedArtists(client.getFollowedArtists(offset, ARTIST_PAGE))
            ShelfPage(page.artists, page.rawCount, last = !page.hasMore)
        }.map { AccountCollection(it.id.toString(), it.name, songCount = it.musicSize, coverUrl = it.coverUrl) }
    }

    private suspend fun recommendedPlaylists(): List<AccountCollection> = ask {
        answer(client.getDailyRecommendedPlaylists()).optJSONArray("recommend")?.mapObjectsNotNull { it.asPlaylist("picUrl") }.orEmpty()
    }

    private suspend fun dailySongs(): List<SongItem> = ask {
        val songs = answer(client.getDailyRecommendedSongs()).optJSONObject("data")?.optJSONArray("dailySongs")
            ?: throw ShelfException("$PLATFORM sent no daily songs")
        parseNeteaseSongDetails(JSONObject().put("code", SUCCESS).put("songs", songs).toString())
    }

    private suspend fun cloudSongs(): List<SongItem> = ask {
        everyPage(PLATFORM, SongItem::id) { offset ->
            val page = parseNeteaseCloudPage(client.getCloudSongsCancellable(offset, CLOUD_PAGE), offset)
            ShelfPage(page.songs, page.consumed, last = !page.hasMore)
        }
    }

    private suspend fun albumSongs(id: String): List<SongItem> = ask {
        val album = parseNeteaseImportAlbum(client.getAlbumDetail(shelfNumber(id, "an album")))
            ?: throw ShelfException("the album $id could not be read")
        album.entries.mapNotNull { it.resolvedSong }
    }

    private suspend fun song(id: String): SongItem? = ask {
        val raw = client.getSongDetailByIdsCancellable(listOf(shelfNumber(id, "a song")))
        answer(raw)
        parseNeteaseSongDetails(raw).firstOrNull()
    }

    private suspend fun lyrics(id: String): AccountLyrics? = ask {
        val lyrics = answer(client.getLyricNew(shelfNumber(id, "a song")))
        fun part(name: String) = lyrics.optJSONObject(name)?.takeUnless { it.isNull("lyric") }?.optString("lyric")?.takeIf(String::isNotBlank)
        part("lrc")?.let { AccountLyrics(it, part("tlyric"), part("romalrc")) }
    }

    private fun answer(raw: String): JSONObject = JSONObject(raw).also { root -> neteaseApiFailureOrNull(root)?.let { throw it } }

    private suspend fun <T> ask(request: suspend () -> T): T = shelfRequest(PLATFORM, client::hasLogin, request)

    private companion object {
        const val SUCCESS = 200
    }
}

private fun JSONObject.asPlaylist(cover: String): AccountCollection? {
    val id = optLong("id").takeIf { it > 0L } ?: return null
    return AccountCollection(
        id = id.toString(),
        title = optString("name"),
        creator = optJSONObject("creator")?.optString("nickname").orEmpty(),
        songCount = optInt("trackCount"),
        coverUrl = secureCover(optString(cover))
    )
}

private fun JSONObject.asAlbum(): AccountCollection? {
    val info = optJSONObject("dataInfo") ?: return null
    val album = info.optJSONObject("data") ?: return null
    val id = album.optLong("id").takeIf { it > 0L } ?: return null
    return AccountCollection(
        id.toString(), album.optString("name"), songCount = album.optInt("size"), coverUrl = secureCover(info.optString("picUrl"))
    )
}

private fun secureCover(url: String): String? = url.replaceFirst("http://", "https://").takeIf { it.startsWith("https://") }
