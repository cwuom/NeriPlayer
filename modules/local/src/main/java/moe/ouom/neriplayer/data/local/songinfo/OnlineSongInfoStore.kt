package moe.ouom.neriplayer.data.local.songinfo

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.remoteSourceIdentityOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.stableKey
import java.io.File
import java.io.IOException

/** 用户给一首在线歌曲换上的歌名、歌手和封面，没换的为 null */
data class SavedSongInfo(val name: String?, val artist: String?, val coverUrl: String?) {
    val isEmpty: Boolean get() = name == null && artist == null && coverUrl == null
}

/**
 * 记住在线歌曲改过的歌名、歌手和封面
 *
 * 本地歌单自己会存这些；而收藏夹、平台歌单里的歌每次打开都重新从平台取，不记下来就只在当前队列里有效。
 * 每次改动追加一行，以最后一行为准，批量补全几百首时不用反复重写整个文件。只存在这台设备上
 */
class OnlineSongInfoStore(private val file: File, scope: CoroutineScope) {
    private val turn = Mutex()
    private var loaded = false

    /** 只在内存里、还没写进文件的；再存一次时要重新写 */
    private val unwritten = HashSet<String>()

    /** 还原过的歌留着一份空的，拿着旧副本的地方才知道要跟着还原 */
    private val saved = MutableStateFlow<Map<String, SavedSongInfo>>(emptyMap())

    /** 有改动就有新值，列表据此重新显示；键是 [keyOf] */
    val changes: StateFlow<Map<String, SavedSongInfo>> = saved.asStateFlow()

    init {
        scope.launch { exclusively {} }
    }

    /** [song] 现在的样子就是用户想要的样子；没能写进文件时返回 false，重启后会丢 */
    suspend fun remember(song: SongItem): Boolean {
        val key = keyOf(song) ?: return true
        val info = SavedSongInfo(song.customName, song.customArtist, song.customCoverUrl)
        return exclusively {
            val known = saved.value[key]
            if (known == info && key !in unwritten) return@exclusively true
            saved.value += key to info
            // 从来没改过名字的歌，只补歌词时不用为它写一行
            if (known == null && info.isEmpty) return@exclusively true
            append(key, info).also { written -> if (written) unwritten -= key else unwritten += key }
        }
    }

    /** 刚启动时文件可能还没读完，等它读完 */
    suspend fun loaded(): OnlineSongInfoStore = also { exclusively {} }

    /** 手里这份可能是改名以前拿到的，换成最新记着的；没有记录过的不动 */
    suspend fun refresh(song: SongItem): SongItem {
        val key = keyOf(song) ?: return song
        return exclusively { latest(song, key) }
    }

    /**
     * 播放统计这类地方存着播放那时候的名字：之后改过或还原过的换成这里记着的，没有记录过的不动
     *
     * 统计里的歌已经没有平台信息，靠它自己的 [key] 才认得准是哪一首
     */
    fun latest(song: SongItem, key: String): SongItem =
        saved.value[key]?.takeUnless { LocalSongSupport.isLocalSong(song, null) }?.let { song.showing(it) } ?: song

    fun applyTo(songs: List<SongItem>): List<SongItem> = if (saved.value.isEmpty()) songs else songs.map(::applyTo)

    /** 歌曲自己已经带着改过的信息时不动它 */
    fun applyTo(song: SongItem): SongItem {
        if (saved.value.isEmpty() || song.carriesOwnInfo()) return song
        return keyOf(song)?.let(saved.value::get)?.takeUnless { it.isEmpty }?.let { song.showing(it) } ?: song
    }

    private fun SongItem.showing(info: SavedSongInfo): SongItem {
        // 模组改过的名字不能当成原名
        val plain = SongLabels.original(this)
        return copy(
            customName = info.name,
            customArtist = info.artist,
            customCoverUrl = info.coverUrl,
            originalName = plain.originalName ?: plain.name,
            originalArtist = plain.originalArtist ?: plain.artist,
            originalCoverUrl = plain.originalCoverUrl ?: plain.coverUrl
        )
    }

    private fun SongItem.carriesOwnInfo() = customName != null || customArtist != null || customCoverUrl != null

    private suspend fun <T> exclusively(work: () -> T): T = withContext(Dispatchers.IO) {
        turn.withLock {
            if (!loaded) load()
            loaded = true
            work()
        }
    }

    private fun load() {
        val lines = try {
            if (file.isFile) file.readLines().filter(String::isNotBlank) else emptyList()
        } catch (error: IOException) {
            NPLogger.w(TAG, "saved song info could not be read", error)
            return
        }
        val entries = LinkedHashMap<String, SavedSongInfo>()
        for (line in lines) {
            val (key, info) = parse(line) ?: continue
            entries[key] = info
        }
        saved.value = entries
        if (lines.size > entries.size * 2 + SPARE_LINES) {
            write { file.writeTextAtomically(entries.entries.joinToString("") { (key, info) -> line(key, info) }) }
        }
    }

    private fun append(key: String, info: SavedSongInfo): Boolean = write {
        file.parentFile?.mkdirs()
        file.appendText(line(key, info))
    }

    /** 存不下时这次运行里仍然有效 */
    private fun write(work: () -> Unit): Boolean = try {
        work()
        true
    } catch (error: IOException) {
        NPLogger.w(TAG, "song info could not be saved", error)
        false
    }

    companion object {
        private const val TAG = "OnlineSongInfo"
        private const val SPARE_LINES = 200

        /** 本地文件的信息由本地歌单和文件标签管，返回 null */
        fun keyOf(song: SongItem): String? =
            if (LocalSongSupport.isLocalSong(song, null)) null else song.remoteSourceIdentityOrNull()?.stableKey() ?: song.stableKey()

        /** 行首也换行：上次写到一半就断电时，坏掉的只有那一行 */
        private fun line(key: String, info: SavedSongInfo): String {
            val json = JsonObject()
            json.addProperty("key", key)
            info.name?.let { json.addProperty("name", it) }
            info.artist?.let { json.addProperty("artist", it) }
            info.coverUrl?.let { json.addProperty("cover", it) }
            return "\n$json\n"
        }

        private fun parse(line: String): Pair<String, SavedSongInfo>? = try {
            val json = JsonParser.parseString(line).asJsonObject
            val text = { name: String -> json.get(name)?.asString?.takeIf(String::isNotBlank) }
            text("key")?.let { it to SavedSongInfo(text("name"), text("artist"), text("cover")) }
        } catch (_: RuntimeException) {
            // 残缺的 JSON 和类型不对的字段抛的是不同的异常，都当这一行没有写过
            null
        }
    }
}
