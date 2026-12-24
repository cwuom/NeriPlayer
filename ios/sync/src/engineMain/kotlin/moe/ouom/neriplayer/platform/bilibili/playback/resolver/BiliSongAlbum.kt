package moe.ouom.neriplayer.platform.bilibili.playback.resolver

/** 安卓把视频编号塞在专辑名里；iOS 另外记着原来那首歌，这里只要写法一致 */
fun buildBiliSongAlbum(cid: Long? = null, bvid: String? = null): String =
    listOfNotNull("Bilibili", cid?.toString(), bvid).joinToString("|")
