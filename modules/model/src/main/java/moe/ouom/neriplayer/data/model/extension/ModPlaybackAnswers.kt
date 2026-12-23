package moe.ouom.neriplayer.data.model.extension

/** 一首歌为什么放不了，[id] 是交给模组的名字 */
enum class ModFailure(val id: String) {
    /** 要登录才能放 */
    Login("login"),

    /** 找不到播放地址 */
    Unavailable("unavailable"),

    /** 有地址，但是读不出来或者解码失败 */
    Playback("playback")
}

/** 放不了时接下来怎么办 */
enum class ModRecovery(val id: String) {
    Retry("retry"), Skip("skip"), Stop("stop");

    companion object {
        fun find(id: String?): ModRecovery? = entries.firstOrNull { it.id == id }
    }
}
