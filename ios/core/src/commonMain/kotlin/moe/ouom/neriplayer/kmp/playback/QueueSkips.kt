package moe.ouom.neriplayer.kmp.playback

import moe.ouom.neriplayer.kmp.model.Song

/** 切歌时要不要跳过队列里的这个位置 */
internal typealias QueueSkips = (Int) -> Boolean

internal val NoSkips: QueueSkips = { false }

/** 切歌时哪些歌不放由它定，「不喜欢」名单用它。只跳过，不改队列 */
internal interface QueueFilter {
    /** 从 [songs] 里切歌时要跳过哪些位置。也会从后台线程调用 */
    fun skipsIn(songs: List<Song>): QueueSkips

    /** 往前切时越过了 [passed]，接着放 [playing]。放到头停下时没有下一首，往回切时没有越过谁 */
    fun onPassed(passed: List<Song>, playing: Song?)
}
