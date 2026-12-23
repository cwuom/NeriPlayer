package moe.ouom.neriplayer.platform.library

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum

private const val PLATFORM = "Bilibili"
private const val SEASON_PREFIX = "season:"

/** 收藏的别人的收藏夹和订阅的视频合集在平台上是同一份名单 */
fun biliAccountShelf(client: BiliClient): AccountShelf = BiliShelfReader(client).shelf

private class BiliShelfReader(private val client: BiliClient) {
    val shelf = AccountShelf(
        collections = mapOf(AccountShelf.PLAYLISTS to ::savedFolders),
        tracks = mapOf(AccountShelf.LATER to ::watchLater),
        contents = mapOf(AccountShelf.PLAYLISTS to ::seasonVideos),
        song = ::song,
        lyrics = null,
        origin = ::origin
    )

    private suspend fun savedFolders(): List<AccountCollection> = folders().map { it.asCollection() }

    /** 应用收藏视频合集时存的标识，见 CollectionSummaryMapping */
    private suspend fun origin(id: String): String? {
        if (!id.startsWith(SEASON_PREFIX)) return null
        val season = season(id)
        return "bili-playlist/v1/COLLECTION/${season.fid}/${season.mid}"
    }

    private suspend fun folders(): List<FavFolder> = ask { account ->
        client.getUserCollectedFavFolders(account, requireAll = true).filter { it.state == 0 && it.mediaId != 0L }
    }

    private suspend fun seasonVideos(id: String): List<SongItem> {
        val season = season(id)
        return ask {
            client.getAllCollectionArchivesResult(season.mid, season.mediaId).all().map {
                video(it.aid, it.bvid, it.title, season.upperName, it.durationSec, it.coverUrl)
            }
        }
    }

    /** 读合集要用发布者的编号，那不该交给模组，所以每次从账号里重新找 */
    private suspend fun season(id: String): FavFolder {
        val number = shelfNumber(id.removePrefix(SEASON_PREFIX), "a collection")
        return folders().firstOrNull { it.isSeason && it.mediaId == number } ?: throw ShelfException("$id is not among the saved collections")
    }

    private suspend fun watchLater(): List<SongItem> = ask {
        client.getAllWatchLaterItemsResult().all().map {
            video(it.aid, it.bvid, it.title, it.uploaderName, it.durationSec, it.coverUrl)
        }
    }

    private suspend fun song(id: String): SongItem? = ask {
        val info = if (id.startsWith("BV")) client.getVideoBasicInfoByBvid(id) else client.getVideoBasicInfoByAvid(shelfNumber(id, "a video"))
        if (info.aid <= 0L) null else video(info.aid, info.bvid, info.title, info.ownerName, info.durationSec, info.coverUrl)
    }

    private suspend fun <T> ask(request: suspend (account: Long) -> T): T {
        val account = client.loginAccountMid()
        return shelfRequest(PLATFORM, { account != null }) { request(checkNotNull(account)) }
    }

    private fun <T> BiliPagedItems<T>.all(): List<T> =
        if (isComplete) items else throw ShelfException("$PLATFORM did not send every page, try again later")
}

private const val ITEM_TYPE_SEASON = 21

private val FavFolder.isSeason get() = itemType == ITEM_TYPE_SEASON

private fun FavFolder.asCollection() = AccountCollection(
    id = if (isSeason) "$SEASON_PREFIX$mediaId" else mediaId.toString(),
    title = title, creator = upperName, songCount = count, coverUrl = coverUrl.ifBlank { null }
)

private fun video(aid: Long, bvid: String, title: String, author: String, durationSec: Int, coverUrl: String) = SongItem(
    id = aid,
    name = title,
    artist = author,
    album = buildBiliSongAlbum(bvid = bvid),
    albumId = 0L,
    durationMs = durationSec * 1_000L,
    coverUrl = coverUrl.ifBlank { null },
    channelId = "bilibili",
    audioId = aid.toString()
)
