package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** 页面上的一次歌词搜索，怎么搜由 [LyricSearchSteps] 决定 */
@Stable
internal class LibraryLyricSearch(background: CoroutineDispatcher = Dispatchers.Default) {
    var view by mutableStateOf(LyricSearchView())
        private set

    /** 能不能联网。结果里的封面也按这个来，只听本地音乐时不去下载 */
    var online by mutableStateOf(false)

    private val steps = LyricSearchSteps(background) { view = it }

    fun askOnline() = steps.askOnline()

    fun clear() = steps.clear()

    /** [otherMatches] 等歌单搜索结束后告诉这里有没有别的结果 */
    suspend fun search(words: String, sources: LyricSearchSources, otherMatches: suspend () -> Boolean) =
        steps.search(words, sources, otherMatches)
}
