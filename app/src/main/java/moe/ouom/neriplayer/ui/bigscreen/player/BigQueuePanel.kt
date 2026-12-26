package moe.ouom.neriplayer.ui.bigscreen.player

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.ui.bigscreen.collection.uniqueSongKeys
import moe.ouom.neriplayer.ui.bigscreen.component.BigSongRow
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl

/** 播放队列；打开时焦点停在正在放的那一首 */
@Composable
internal fun ColumnScope.BigQueuePanel(onPlay: (Int) -> Unit) {
    val queue by PlayerManager.currentQueueFlow.collectAsStateWithLifecycle()
    val current by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val currentKey = remember(current) { current?.stableKey() }
    val keys = remember(queue) { uniqueSongKeys(queue) }
    val playingIndex = remember(queue, currentKey) { queue.indexOfFirst { it.stableKey() == currentKey } }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (playingIndex - 2).coerceAtLeast(0))
    val playing = remember { FocusRequester() }
    var entered by remember { mutableStateOf(false) }
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().focusProperties {
            onEnter = {
                if (!entered && playingIndex >= 0) playing.requestFocus()
                entered = true
            }
        }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp)
    ) {
        itemsIndexed(queue, key = { index, _ -> keys[index] }) { index, song ->
            BigSongRow(
                song = song,
                coverUrl = rememberOnlineSongRowCoverUrl(song, downloads),
                playing = index == playingIndex,
                modifier = if (index == playingIndex) Modifier.focusRequester(playing) else Modifier,
                onClick = { onPlay(index) }
            )
        }
    }
}
