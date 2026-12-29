package moe.ouom.neriplayer.ui.car.drive

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.service.car.findCarLibrarySongs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.collection.CollectionPlayRequest
import moe.ouom.neriplayer.ui.bigscreen.collection.uniqueSongKeys
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.search.rememberBigPlatformSearch
import moe.ouom.neriplayer.ui.bigscreen.search.rememberBigSearch
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.common.appearLate
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModTabs
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberExploreSourceOrder
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource

/** 第一首已经放起来了，再给几首换着听，不用往下找 */
private const val AnswerLimit = 6

/** 说的一句话。每说一次都是新的，同样的话再说一遍也重新找。[request] 用来认出后来有没有点别的 */
internal class CarVoiceQuestion(val words: String, val request: CollectionPlayRequest)

@Immutable
internal data class CarVoiceAnswer(val songs: List<SongItem> = emptyList(), val searching: Boolean = false, val failed: Boolean = false)

/** 先在自己的歌里找，没有再到网上搜。找到就直接放第一首，不用再按 */
@Composable
internal fun rememberCarVoiceAnswer(question: CarVoiceQuestion, find: (Context, String) -> List<SongItem> = ::findCarLibrarySongs): CarVoiceAnswer {
    val screen = LocalBigScreen.current
    val context = LocalContext.current
    val own by produceState<List<SongItem>?>(null, question) {
        value = withContext(Dispatchers.Default) { find(context, question.words) }
    }
    val localOnly = rememberLocalOnlySetting()
    val online = own?.isEmpty() == true && !screen.offlineMode && !localOnly
    var found by remember(question) { mutableStateOf(CarVoiceAnswer(searching = true)) }
    if (online) CarFreshModels { CarOnlineVoice(question) { found = it } }
    val answer = if (online) found else CarVoiceAnswer(own.orEmpty(), searching = own == null)
    var played by remember(question) { mutableStateOf(false) }
    LaunchedEffect(question, answer.songs.isNotEmpty()) {
        if (played || answer.songs.isEmpty()) return@LaunchedEffect
        played = true
        // 还在找的时候按了随机播放，就只列出来，不换掉正在放的
        if (question.request.isCurrent()) screen.play(answer.songs, 0)
    }
    return answer
}

/** 用自己的一份搜索状态，不动搜索页里正在看的结果 */
@Composable
private fun CarOnlineVoice(question: CarVoiceQuestion, onAnswer: (CarVoiceAnswer) -> Unit) {
    val source = rememberCarVoiceSource() ?: return
    val screen = LocalBigScreen.current
    val vm: ExploreViewModel = viewModel()
    val platform = rememberBigPlatformSearch(source, question.words, attempt = 0, vm, screen.offlineMode)
    val state = rememberBigSearch(source, question.words, attempt = 0, platform, screen.offlineMode)
    var asked by remember { mutableStateOf(false) }
    // 刚打开的那一刻还没开始搜，这时没有结果不等于没找到
    LaunchedEffect(state.searching) { if (state.searching) asked = true }
    val done = state.songs.isNotEmpty() || state.error != null || asked && !state.searching
    LaunchedEffect(state.songs, done, state.error) {
        onAnswer(CarVoiceAnswer(state.songs, searching = !done, failed = state.error != null))
    }
}

/** 用户排在最前面、又能搜歌的来源。顺序和模组还没读出来时返回空，免得先搜错地方 */
@Composable
private fun rememberCarVoiceSource(): SearchSource? {
    val order = rememberExploreSourceOrder(rememberIsInternational())
    val mods = rememberModTabs("search")
    if (!order.loaded || mods == null) return null
    val searchable = mods.filter { tab -> tab.sources.any { it.answers("search") } }.map { it.id }
    return carVoiceSource(order.sources, searchable)
}

internal fun carVoiceSource(sources: List<SearchSource>, searchableMods: List<String>): SearchSource =
    sources.firstOrNull {
        if (it is SearchSource.Mod) {
            it.tab in searchableMods
        } else {
            it != SearchSource.LINK_RECOGNITION && it != SearchSource.NETEASE_PODCAST
        }
    } ?: SearchSource.NETEASE

/** 找到的歌，正在放的那首亮着 */
internal fun LazyGridScope.carVoiceSongs(answer: CarVoiceAnswer) {
    val songs = answer.songs.take(AnswerLimit)
    val keys = uniqueSongKeys(songs)
    itemsIndexed(songs, key = { index, _ -> "song/${keys[index]}" }) { index, song ->
        val screen = LocalBigScreen.current
        val playing by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
        val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
        CarDriveTile(
            text = song.displayName(),
            detail = song.displayArtist(),
            onClick = { screen.play(answer.songs, index) },
            focusKey = "song/${keys[index]}",
            colors = if (playing?.stableKey() == song.stableKey()) BigSurfaceDefaults.selected() else BigSurfaceDefaults.filled()
        ) { CarDriveCoverPicture(rememberOnlineSongRowCoverUrl(song, downloads)) }
    }
}

@Composable
internal fun CarVoiceNothing(question: CarVoiceQuestion, failed: Boolean) = Text(
    stringResource(if (failed) CoreCommonR.string.search_error else AppR.string.local_library_search_empty),
    style = CarDriveTitle,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp).appearLate(question)
)
