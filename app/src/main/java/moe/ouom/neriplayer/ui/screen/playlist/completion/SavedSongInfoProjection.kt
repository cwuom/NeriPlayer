package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stats.TrackStat

/** 平台歌单每次打开都是原始信息，换成这台设备记着的歌名、歌手和封面；存好或还原以后马上跟着变 */
@Composable
internal fun rememberWithSavedInfo(songs: List<SongItem>, store: OnlineSongInfoStore = AppContainer.onlineSongInfo): List<SongItem> {
    val saved by store.changes.collectAsState()
    return remember(songs, store, saved) { store.applyTo(songs) }
}

/** 统计里记的是播放那时候的名字，显示时用 [song] 现在的 */
internal fun TrackStat.showing(song: SongItem): TrackStat =
    copy(customName = song.customName, customArtist = song.customArtist, customCoverUrl = song.customCoverUrl)
