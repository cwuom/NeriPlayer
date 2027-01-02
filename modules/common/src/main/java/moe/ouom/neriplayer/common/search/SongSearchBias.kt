package moe.ouom.neriplayer.common.search

/** 搜歌时各处文字的轻重，越小越靠前。安卓和 iOS 用同一份，同一个词搜出来的先后才一样 */
object SongSearchBias {
    const val TITLE = 0
    const val TITLE_VARIANT = 4
    const val ARTIST = 24
    const val ARTIST_VARIANT = 28
    const val ALBUM = 40
    const val ALBUM_VARIANT = 44
    const val ORIGINAL_TITLE = 52
    const val ORIGINAL_ARTIST = 56
    const val FILE_NAME = 64
    const val FILE_PATH = 72
    const val IDENTIFIER = 84
}
