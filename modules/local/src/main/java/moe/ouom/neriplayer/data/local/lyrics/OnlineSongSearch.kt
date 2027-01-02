package moe.ouom.neriplayer.data.local.lyrics

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.lyrics.search.lyricSearchWeight

/** 输入的可能是译名，也可能是一句歌词，联网时两样一起找 */
class OnlineSongSearch(private val names: OnlineNameSearch, private val lyrics: OnlineLyricSearch) {
    suspend fun search(library: LyricLibrary, words: String, key: String): OnlineLyricResult = coroutineScope {
        val weight = lyricSearchWeight(key)
        val named = async { if (weight <= LONGEST_NAME) names.search(library, words) else notAsked }
        val sung = async { if (weight >= SHORTEST_LYRIC) lyrics.search(library, words, key) else notAsked }
        merge(named.await(), sung.await(), everyVersion = library.onlyThese)
    }

    private fun merge(named: OnlineLyricResult, sung: OnlineLyricResult, everyVersion: Boolean): OnlineLyricResult {
        if (named.hits.isEmpty()) {
            val found = sung.hits.isNotEmpty() || sung.elsewhere != null
            // 有一样没问到就不能说都没有，要能重试
            return sung.copy(failed = !found && (named.failed || sung.failed))
        }
        // 同一首歌只留先给出的那条，所以只有歌名一样的排在最后；译名已经对上了，歌词没核对过的那些多半不相干
        val (sameSongs, sameTitles) = named.hits.partition { it.sameSong }
        return OnlineLyricResult((sameSongs + sung.hits.filter { it.isCertain } + sameTitles).withoutRepeats(everyVersion))
    }

    private companion object {
        val notAsked = OnlineLyricResult(emptyList())

        /** 四个汉字或八个字母起才当成歌词，更短的平台给的多半不相干 */
        const val SHORTEST_LYRIC = 8

        /** 三十个汉字或六十个字母，再长就不会是歌名了 */
        const val LONGEST_NAME = 60
    }
}
