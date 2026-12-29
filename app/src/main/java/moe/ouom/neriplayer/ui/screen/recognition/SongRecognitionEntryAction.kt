package moe.ouom.neriplayer.ui.screen.recognition

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.page.ModBarButtons

/** 打开听歌识曲页的回调，由导航宿主提供；拿不到回调时入口不显示 */
internal val LocalOpenSongRecognition = compositionLocalOf<(() -> Unit)?> { null }

/** 探索页右上角的按钮：听歌识曲，然后是模组加的 */
@Composable
internal fun RowScope.ExploreBarActions() {
    SongRecognitionEntryAction()
    ModBarButtons(ModBars.EXPLORE)
}

@Composable
private fun SongRecognitionEntryAction() {
    val open = LocalOpenSongRecognition.current ?: return
    HapticIconButton(onClick = open) {
        Icon(imageVector = Icons.Rounded.Mic, contentDescription = stringResource(R.string.song_recognition_title))
    }
}
