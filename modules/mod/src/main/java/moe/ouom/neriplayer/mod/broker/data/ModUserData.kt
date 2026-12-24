package moe.ouom.neriplayer.mod.broker.data

import java.time.LocalDate
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.ModLyrics

/**
 * 用户自己的更多数据：收听记录、下载的歌、收藏的歌单和歌手，还有平台账号里看得到的内容
 *
 * 都由应用读写。交给模组的只有歌和数字，没有文件位置、登录凭据和用户的编号
 */
class ModUserData(
    val history: ModHistory,
    val downloads: ModDownloads,
    val playlists: ModLibraryEdits,
    val saved: ModSavedCollections,
    val shelves: ModPlatformShelves,
    val consent: ModConsent
)

enum class ModHistoryOrder(val id: String) {
    Plays("plays"), Time("time"), Recent("recent"), First("first");

    companion object {
        fun find(id: String): ModHistoryOrder? = entries.firstOrNull { it.id == id }
    }
}

/** 头尾两天都算在内，为空的那一头不限。跳过前 [after] 条，最多给 [limit] 条 */
data class ModHistoryQuery(
    val from: LocalDate? = null, val to: LocalDate? = null, val order: ModHistoryOrder = ModHistoryOrder.Plays,
    val after: Int = 0, val limit: Int = 1
)

class ModPlays(val count: Long, val listenMs: Long, val firstAt: Long, val lastAt: Long)

/** [day] 只在按天列出时才有 */
class ModPlayedSong(val song: SongItem, val plays: ModPlays, val day: String? = null)

/** 一位歌手或一张专辑 */
class ModPlayedGroup(val name: String, val songs: Long, val plays: Long, val listenMs: Long, val coverUrl: String?)
class ModPlayedDay(val day: String, val songs: Long, val plays: Long, val listenMs: Long)

/** [weekdays] 从周一开始。[undated] 表示有一部分老记录不知道是哪一天的，按天和按时段的数字加起来会少一些 */
class ModHistorySummary(
    val songs: Long, val artists: Long, val albums: Long, val plays: Long, val listenMs: Long, val activeDays: Long,
    val firstAt: Long?, val weekdays: List<Long>, val hours: List<Long>, val undated: Boolean
)

/** 收听统计，只读。汇总由数据库算，这里不留副本 */
interface ModHistory {
    suspend fun summary(query: ModHistoryQuery): ModHistorySummary

    /** 某一天听过的某一首歌，最近的在前 */
    suspend fun records(query: ModHistoryQuery): List<ModPlayedSong>
    suspend fun songs(query: ModHistoryQuery): List<ModPlayedSong>
    suspend fun artists(query: ModHistoryQuery): List<ModPlayedGroup>
    suspend fun albums(query: ModHistoryQuery): List<ModPlayedGroup>
    suspend fun days(query: ModHistoryQuery): List<ModPlayedDay>

    /** 和 [songs] 一一对应，没听过的是 null */
    suspend fun of(songs: List<SongItem>): List<ModPlays?>
}

/** [format] 是文件的扩展名，小写，不知道时为空 */
class ModDownload(val song: SongItem, val sizeBytes: Long, val format: String, val downloadedAt: Long)

/** [songs] 和 [sizeBytes] 是全部符合条件的，不只这一页 */
class ModDownloadPage(val items: List<ModDownload>, val songs: Int, val sizeBytes: Long)

interface ModDownloads {
    /** 最近下载的在前。[query] 为空时是全部 */
    suspend fun list(query: String, after: Int, limit: Int): ModDownloadPage
    suspend fun has(songs: List<SongItem>): List<Boolean>

    /** 走平时的下载，其他模组和流量提醒照样会过问。返回真的开始了几首，被其他模组拦下的不算 */
    suspend fun start(songs: List<SongItem>): Int

    /** 连同文件一起删，返回删掉的数量 */
    suspend fun delete(songs: List<SongItem>): Int
}

/** 改用户的本地歌单，和在界面上改走同一条路 */
interface ModLibraryEdits {
    /** 用户自己建的歌单。没有这个歌单，或者它是应用自带的，都抛 IOException */
    suspend fun own(playlistId: Long): ModLibraryPlaylist

    /** 返回最后用的名字：应用会截短太长的，也不让两个歌单同名 */
    suspend fun rename(playlistId: Long, title: String): String

    /** [songs] 按给的顺序排到最前，没提到的跟在后面 */
    suspend fun reorder(playlistId: Long, songs: List<SongItem>)
    suspend fun delete(playlistId: Long)
}

enum class ModCollectionKind(val id: String) {
    Playlist("playlist"), Album("album"), Artist("artist");

    companion object {
        fun find(id: String): ModCollectionKind? = entries.firstOrNull { it.id == id }
    }
}

/** 别人的歌单、一张专辑或一位歌手。[platform]、[kind] 和 [id] 合起来才指得明白是哪一个 */
data class ModCollection(
    val platform: String, val kind: ModCollectionKind, val id: String, val title: String = "", val creator: String = "",
    val songCount: Int? = null, val coverUrl: String? = null, val savedAt: Long? = null
) {
    fun sameAs(other: ModCollection): Boolean = platform == other.platform && kind == other.kind && id == other.id
}

/** 用户在应用里收藏的歌单、专辑和歌手，存在手机上，和平台账号里的收藏是两回事 */
interface ModSavedCollections {
    suspend fun all(): List<ModCollection>

    /** 收藏时记下的歌，不用联网 */
    suspend fun songs(item: ModCollection): List<SongItem>
    suspend fun save(item: ModCollection, songs: List<SongItem>)
    suspend fun remove(item: ModCollection)
}

/** 登录的平台账号里除了自己的歌单还看得到什么。只读，名单读不完整时抛 IOException */
interface ModPlatformShelves {
    suspend fun offers(platform: String): List<String>
    suspend fun collections(platform: String, what: String): List<ModCollection>
    suspend fun tracks(platform: String, what: String): List<SongItem>
    suspend fun songs(item: ModCollection): List<SongItem>
    suspend fun song(platform: String, id: String): SongItem?
    suspend fun lyrics(platform: String, id: String): ModLyrics?
}

enum class ModConsentAction { DeletePlaylist, DeleteDownloads, StartDownloads }

/** 删歌单时给出 [title] 和里面有几首歌，其他时候列出 [songs] */
class ModConsentRequest(
    val action: ModConsentAction, val songs: List<SongItem>, val title: String = "", val songCount: Int = songs.size
)

/** 由应用弹窗问用户，模组改不了里面写的内容。关掉弹窗算不同意 */
fun interface ModConsent {
    suspend fun ask(modName: String, request: ModConsentRequest): Boolean
}
