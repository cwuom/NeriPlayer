package moe.ouom.neriplayer.ui.car.drive

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigSwap
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.car.CarButtonSizes
import moe.ouom.neriplayer.ui.car.CarFavoriteButton
import moe.ouom.neriplayer.ui.car.CarFrame
import moe.ouom.neriplayer.ui.car.CarPlayModeButton
import moe.ouom.neriplayer.ui.car.CarPlayerCard
import moe.ouom.neriplayer.ui.car.CarPlayerStart
import moe.ouom.neriplayer.ui.car.CarTransport
import moe.ouom.neriplayer.ui.car.carPlayerWidth
import moe.ouom.neriplayer.ui.car.playFirst
import moe.ouom.neriplayer.ui.component.common.CoverSwap
import moe.ouom.neriplayer.ui.theme.inAppFont

/** 驾驶时的按钮再大一档，余光扫一眼就能按准 */
internal val CarDriveButtons = CarButtonSizes(play = 104.dp, skip = 80.dp, side = 72.dp)

/** 驾驶时要看清的字，歌名、歌单名和提示都用它 */
internal val CarDriveTitle: TextStyle @Composable @ReadOnlyComposable get() = DriveTitle.inAppFont()
private val DriveTitle = TextStyle(fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold)

private const val PaneShare = 0.46f
private val PaneMaxWidth = 420.dp
private val BarHeight = 246.dp
private val CoverShape = RoundedCornerShape(20.dp)

/** 封面以外的内容要占这么高，剩下的都给封面 */
private val PaneFixedHeight = 326.dp
private val MinCover = 84.dp
private val BarCover = 72.dp

/** 驾驶模式：一边是大按钮的播放器，一边是点一下就放的歌单。没有歌词、进度条、设置、登录和要打字的地方 */
@Composable
internal fun CarDriveShell(state: BigAppState, mode: CarDriveMode, wide: Boolean) {
    val content = remember { FocusRequester() }
    val song = state.visual.song
    val cover = state.visual.displayCoverUrl
    val lists = rememberCarDriveLists(state)
    // 旁边有歌单能点时，不叫人停车去登录
    val hint = if (lists.isEmpty()) AppR.string.car_drive_empty else AppR.string.car_drive_pick
    CarFrame(wide, content, page = { CarDrivePage(lists, playing = song != null, mode, it) }) { modifier ->
        if (wide) CarDrivePane(song, cover, hint, modifier.fillMaxHeight().width(carPlayerWidth(CarDriveButtons, PaneShare, PaneMaxWidth)))
        else CarDriveBar(song, cover, hint, modifier.fillMaxWidth().height(BarHeight).padding(start = 12.dp, top = 10.dp, end = 12.dp, bottom = 10.dp))
    }
}

@Composable
internal fun CarDrivePane(song: SongItem?, coverUrl: String?, @StringRes hint: Int, modifier: Modifier) = CarPlayerCard(modifier) {
    if (song == null) return@CarPlayerCard CarPlayerStart(stacked = true, Modifier.fillMaxSize().padding(16.dp), hint)
    val play = remember { FocusRequester() }
    BoxWithConstraints(Modifier.playFirst(play).fillMaxSize().padding(horizontal = 14.dp, vertical = 14.dp)) {
        val cover = (maxHeight - PaneFixedHeight).coerceAtMost(maxWidth)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            if (cover >= MinCover) {
                CarDriveCover(coverUrl, cover)
                CarDriveSong(song, TextAlign.Center, Modifier.padding(top = 12.dp))
            } else {
                CarDriveHeadline(song, coverUrl, MinCover)
            }
            Spacer(Modifier.weight(1f))
            CarTransport(play, Modifier.padding(vertical = 14.dp), CarDriveButtons)
            Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                CarFavoriteButton(song, CarDriveButtons.side)
                CarPlayModeButton(CarDriveButtons.side)
            }
        }
    }
}

@Composable
internal fun CarDriveBar(song: SongItem?, coverUrl: String?, @StringRes hint: Int, modifier: Modifier) = CarPlayerCard(modifier) {
    if (song == null) return@CarPlayerCard CarPlayerStart(stacked = false, Modifier.fillMaxSize().padding(16.dp), hint)
    val play = remember { FocusRequester() }
    Column(Modifier.playFirst(play).fillMaxSize().padding(horizontal = 10.dp, vertical = 12.dp), verticalArrangement = Arrangement.SpaceBetween) {
        CarDriveHeadline(song, coverUrl, BarCover)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            CarFavoriteButton(song, CarDriveButtons.side)
            CarTransport(play, Modifier, CarDriveButtons)
            CarPlayModeButton(CarDriveButtons.side)
        }
    }
}

/** 地方矮时封面缩成一小块，放在歌名旁边 */
@Composable
private fun CarDriveHeadline(song: SongItem, coverUrl: String?, cover: Dp) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        CarDriveCover(coverUrl, cover)
        CarDriveSong(song, TextAlign.Start, Modifier.weight(1f))
    }

@Composable
private fun CarDriveCover(url: String?, size: Dp) =
    CoverSwap(url, Modifier.size(size)) { BigCover(it, size, Modifier.size(size), shape = CoverShape) }

/** 名字太长就换行、再长就省略，行驶时不让字自己滚动 */
@Composable
private fun CarDriveSong(song: SongItem, align: TextAlign, modifier: Modifier) = BigSwap(song, key = { it.stableKey() }, modifier) { shown ->
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (align == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start) {
        Text(songTitleText(shown), style = CarDriveTitle, color = LocalContentColor.current, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = align)
        BigLine(shown.displayArtist(), BigText.title, alpha = 0.72f)
    }
}
