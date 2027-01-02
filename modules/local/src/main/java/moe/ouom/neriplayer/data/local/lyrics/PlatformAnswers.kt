package moe.ouom.neriplayer.data.local.lyrics

import android.database.sqlite.SQLiteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger

/** 挨个问几个平台。曲库刷新时同一句话会再搜一遍，记住最近几次的回答就不用再问 */
internal class PlatformAnswers<T : Any>(private val tag: String, private val sources: List<suspend (words: String) -> T>) {
    private val answers = object : LinkedHashMap<Pair<Int, String>, T>() {
        override fun removeEldestEntry(eldest: Map.Entry<Pair<Int, String>, T>): Boolean = size > MAX_ANSWERS
    }

    val indices: IntRange get() = sources.indices

    /** 第 [index] 个平台的回答，没问到时为空 */
    suspend fun ask(index: Int, words: String): T? {
        val question = index to words
        synchronized(answers) { answers[question] }?.let { return it }
        return try {
            val answer = withTimeoutOrNull(ANSWER_TIMEOUT_MS) { sources[index](words) }
            if (answer == null) NPLogger.w(tag, "Search source $index took too long")
            answer?.also { synchronized(answers) { answers[question] = it } }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(tag, "Search source $index did not answer", error)
            null
        }
    }

    private companion object {
        const val MAX_ANSWERS = 8

        /** 底层会反复重试，网络很差时能拖两分钟，这里到点就当作没问到 */
        const val ANSWER_TIMEOUT_MS = 15_000L
    }
}

/** 缓存过的网易云歌单。按编号和歌名查，不用把歌单全读出来 */
internal class CachedPlaylists(
    private val find: suspend (ids: Collection<Long>, titles: Collection<String>) -> List<LyricLibrarySong>
) {
    /** [library] 里的歌，再加上缓存歌单里可能对得上的。缓存读不出来时，内存里的歌单还能照常找 */
    suspend fun entriesWith(library: LyricLibrary, ids: Set<Long>, titles: Set<String>): List<LyricLibraryEntry> {
        if (library.onlyThese) return library.entries
        return library.entries + try {
            LyricLibrary(find(ids, titles).asSequence()).entries
        } catch (error: SQLiteException) {
            NPLogger.w(TAG, "Cached playlists could not be searched", error)
            emptyList()
        }
    }

    private companion object {
        const val TAG = "CachedPlaylists"
    }
}
