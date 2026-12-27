package moe.ouom.neriplayer.data.model.comments

/** 网易云把歌曲、播客的一期和整档播客的评论分开放，[prefix] 后面接各自的编号 */
enum class NeteaseCommentThread(val prefix: String) {
    SONG("R_SO_4_"),

    /** 编号是节目的，不是那期音频对应的歌曲 */
    PODCAST_EPISODE("A_DJ_1_"),
    PODCAST("A_DR_14_")
}
