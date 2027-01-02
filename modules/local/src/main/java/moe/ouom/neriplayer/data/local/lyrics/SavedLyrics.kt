package moe.ouom.neriplayer.data.local.lyrics

import java.io.Closeable
import moe.ouom.neriplayer.data.model.SongItem

/** 本机存过的歌词，跟着歌曲一起存的不算。安卓和 iOS 存的地方不同，搜索的规则是同一套 */
internal interface SavedLyrics {
    /** 存进新的或者删掉过，就和上次不一样 */
    suspend fun revision(): Long

    /** 读不出来时为空，这和一首都没存过不是一回事 */
    suspend fun all(): List<SavedLyric>?

    /** [song] 自己存了的那样以存的为准，不从这里拿；已经不在时没有歌词 */
    suspend fun tracksFor(song: SongItem, key: String): List<List<String>>
}

/** 存着的一份歌词。[stamp] 变了说明改过；[read] 读不出来时抛 [java.io.IOException]，下次再读 */
internal class SavedLyric(val key: String, val stamp: Long, val read: suspend () -> List<List<String>>)

/** [body] 是归一后的歌词，[stamp] 变了说明来源改过，要重新读 */
internal class LyricIndexRow(val key: String, val stamp: Long, val body: String)

/** 能搜的歌词文字，一首歌一行。里面的内容都能从原来的歌词重新算出来，只在搜索时打开，用完就关 */
internal interface LyricIndex : Closeable {
    /** 刚建出来的，里面还是空的 */
    val isNew: Boolean

    fun stamps(): Map<String, Long>

    /** 歌词里有 [key] 这句话的那些行 */
    fun find(key: String): Set<String>

    fun put(rows: List<LyricIndexRow>)

    fun remove(keys: Collection<String>)
}
