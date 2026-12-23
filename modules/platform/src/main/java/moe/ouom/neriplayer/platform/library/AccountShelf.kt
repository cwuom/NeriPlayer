package moe.ouom.neriplayer.platform.library

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.model.SongItem

/**
 * 账号里看得到、改不了的歌单、专辑或歌手
 *
 * [creator] 是显示用的名字。[songCount] 平台没说时是 null
 */
data class AccountCollection(
    val id: String, val title: String, val creator: String = "", val songCount: Int? = null, val coverUrl: String? = null
)

data class AccountLyrics(val lyric: String, val translated: String? = null, val romanized: String? = null)

/**
 * 除了自己建的歌单，账号里还能看到什么。只读
 *
 * 平台有哪几样就登记哪几样。名单要么读完整，要么抛 IOException，不会悄悄少一截
 */
class AccountShelf(
    val collections: Map<String, suspend () -> List<AccountCollection>>,
    val tracks: Map<String, suspend () -> List<SongItem>>,
    /** 专辑和视频合集不能按歌单读，按种类登记在这里 */
    val contents: Map<String, suspend (id: String) -> List<SongItem>>,
    val song: suspend (id: String) -> SongItem?,
    val lyrics: (suspend (id: String) -> AccountLyrics?)?,
    /** 应用自己重新打开它要用的标识，没有时是 null */
    val origin: suspend (id: String) -> String? = { null }
) {
    val offers: List<String> get() = (collections.keys + tracks.keys + listOfNotNull(LYRICS.takeIf { lyrics != null })).toList()

    companion object {
        const val PLAYLISTS = "playlists"
        const val ALBUMS = "albums"
        const val ARTISTS = "artists"
        const val RECOMMENDED = "recommended"
        const val DAILY = "daily"
        const val CLOUD = "cloud"
        const val LATER = "later"
        const val LYRICS = "lyrics"
    }
}

/** 自己写的说明，可以原样交给模组 */
internal class ShelfException(message: String) : IOException(message)

/**
 * 读一次账号内容。[request] 里除了 [ShelfException]，别的错误只留下平台给的数字
 *
 * 客户端会把对方的回答整段写进错误说明，里面可能有账号信息，不能跟着错误一起到脚本里
 */
internal suspend fun <T> shelfRequest(platform: String, signedIn: () -> Boolean, request: suspend () -> T): T = accountRequest(platform) {
    requireSignedIn(signedIn(), platform)
    try {
        request()
    } catch (known: ShelfException) {
        throw known
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        throw IOException("$platform ${withoutAnswer(failed)}", failed)
    }
}

private fun withoutAnswer(failure: Exception): String {
    val code = if (failure is IOException) FAILURE_CODE.find(failure.message.orEmpty())?.groupValues?.get(1) else null
    return if (code == null) "could not be reached or sent an unexpected answer" else "refused the request ($code)"
}

/** [consumed] 是这一页在平台那边占几条，跳过的也算 */
internal class ShelfPage<T>(val items: List<T>, val consumed: Int, val last: Boolean)

/** 一直读到最后一页。平台反复给同一页，或者说还有却什么都没给时，宁可报错，也不能把读到一半的名单当成全部 */
internal suspend fun <T, K> everyPage(
    platform: String, key: (T) -> K, read: suspend (offset: Int) -> ShelfPage<T>
): List<T> {
    val found = LinkedHashMap<K, T>()
    var offset = 0
    repeat(MAX_SHELF_PAGES) {
        currentCoroutineContext().ensureActive()
        val page = read(offset)
        val known = found.size
        page.items.forEach { found.putIfAbsent(key(it), it) }
        if (page.last) return found.values.toList()
        if (page.consumed == 0) throw ShelfException("$platform said there was more but sent nothing, try again later")
        if (page.items.isNotEmpty() && found.size == known) throw ShelfException("$platform kept sending the same page, try again later")
        offset += page.consumed
    }
    throw ShelfException("$platform has more entries than can be read at once")
}

/** 编号是数字，前面带加号或零的不是平台给过的 */
internal fun shelfNumber(id: String, what: String): Long =
    id.toLongOrNull()?.takeIf { it > 0L && "$it" == id } ?: throw ShelfException("$id is not $what")

private const val MAX_SHELF_PAGES = 200
private val FAILURE_CODE = Regex("(?:HTTP |failed: |code=)(-?\\d{1,6})\\b")
