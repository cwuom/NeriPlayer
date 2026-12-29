package moe.ouom.neriplayer.data.model.settings.playback

/** 播放页的样子。ID 会写进设置和备份，不能随显示名称变化 */
enum class NowPlayingStyle(val id: String) {
    /** 方形大封面，下面是可以自己排的工具栏 */
    COVER("cover"),

    /** 经典唱片：封面是转动的唱片，左右滑动换歌，底部只留常用的几个按钮 */
    VINYL("vinyl");

    companion object {
        const val DEFAULT_ID = "cover"

        /** 认不出的值当作默认样式，新版本的备份拿到旧版本里也能打开 */
        fun decode(raw: String?): NowPlayingStyle = entries.firstOrNull { it.id == raw } ?: COVER
    }
}
