package moe.ouom.neriplayer.platform.library

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import org.json.JSONException

/** [id] 只属于列出它的那个账号，换了账号就用不了。[liked] 是平台自己的“我喜欢的音乐” */
data class AccountPlaylist(
    val id: String, val title: String, val songCount: Int, val liked: Boolean = false, val coverUrl: String? = null
)

/**
 * 用户登录的账号里自己的歌单
 *
 * 没登录、平台没有这项功能、平台拒绝和没能读完整都抛 IOException。写入的请求只发一次，结果不明时不重发。
 * 要改很多首时分几次发，中途被拒绝就停下，返回已经改好的数量，一首都没改成才算失败
 */
interface AccountLibrary {
    val signedIn: Boolean

    /** 只列自己建的，别人的歌单改不了 */
    suspend fun playlists(): List<AccountPlaylist>
    suspend fun songs(playlistId: String): List<SongItem>

    /** [songs] 里现在就在这个歌单里的那些，歌名等内容以账号里的为准 */
    suspend fun find(playlistId: String, songs: List<SongItem>): List<SongItem>
    suspend fun search(query: String): List<SongItem>

    /** 在这个平台上找同一首歌，没有像样的结果时是 null */
    suspend fun match(wanted: ImportTrackCandidate): AccountSongMatch?

    /** 建一个只有自己看得到的歌单，返回编号 */
    suspend fun create(title: String): String

    /** 已经在里面的跳过，返回加进去的数量 */
    suspend fun add(playlistId: String, songs: List<SongItem>): Int

    /** 返回删掉的数量 */
    suspend fun remove(playlistId: String, songs: List<SongItem>): Int
    suspend fun setLiked(song: SongItem, liked: Boolean)
}

/**
 * 各个平台的客户端在后台线程上用，读不懂的回答也算请求失败
 *
 * 客户端会把对方的回答整段写进错误说明，里面可能有账号信息，不能跟着错误一起到脚本里
 */
internal suspend fun <T> accountRequest(platform: String, request: suspend () -> T): T = withContext(Dispatchers.IO) {
    try {
        request()
    } catch (unexpected: JSONException) {
        throw IOException("$platform sent an unexpected answer", unexpected)
    } catch (refused: IOException) {
        val message = refused.message ?: throw refused
        val told = withoutAnswer(message)
        // 换了说明才包一层，连不上网之类的还要靠异常的类型认出来
        throw if (told == message) refused else IOException(told.ifBlank { "$platform sent an unexpected answer" }, refused)
    }
}

/** 状态码后面，或者第一个大括号或尖括号起，都当作对方的回答原文 */
private fun withoutAnswer(message: String): String =
    (STATUS.find(message)?.value ?: message.takeWhile { it != '{' && it != '<' }).trimEnd(' ', ':')

private val STATUS = Regex("^.*?(?:(?:HTTP |failed: )\\d{3}|code=-?\\d+|with code -?\\d+)\\b")

/** 一首都没加进去时的说明，[refusal] 是平台拒绝时给的状态码，没等到答复时是 null */
internal fun neteaseSongsNotAdded(refusal: Int?): String =
    if (refusal != null) "NetEase refused the songs with code $refusal"
    else "NetEase did not confirm the songs, look at the playlist before trying again"

/** 两次写入之间停多久，连着写容易被平台拦下 */
internal const val WRITE_PAUSE_MS = 200L

/** 每次改 [size] 个，中间停一下。模组随时可能被停用，所以每次都先看还要不要继续 */
internal suspend fun <T> inSteps(items: List<T>, size: Int, pauseMs: Long, change: suspend (List<T>) -> Unit): Int {
    var done = 0
    for (some in items.chunked(size)) {
        if (done > 0) delay(pauseMs)
        currentCoroutineContext().ensureActive()
        try {
            change(some)
        } catch (refused: Exception) {
            if (done == 0 || !stopsHere(refused)) throw refused
            NPLogger.w("AccountLibrary", "stopped after $done of ${items.size}", refused)
            return done
        }
        done += some.size
    }
    return done
}

/** 平台拒绝、回答读不懂，或者中途换了账号。前面做完的仍然算数 */
private fun stopsHere(error: Exception) =
    error is IOException || error is JSONException || error is IllegalStateException && error !is CancellationException

internal fun requireSignedIn(signedIn: Boolean, platform: String) {
    if (!signedIn) throw IOException("not signed in to $platform")
}

/** `+12` 和 `012` 也读得成数字，但那不是平台给过的编号 */
internal fun playlistNumber(id: String): Long =
    id.toLongOrNull()?.takeIf { it > 0L && "$it" == id } ?: throw IOException("$id is not a playlist")
