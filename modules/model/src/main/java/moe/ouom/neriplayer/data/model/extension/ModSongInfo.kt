package moe.ouom.neriplayer.data.model.extension

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * 模组随歌曲给出的资料，和歌曲存在一起，重启以后还能打开歌手和专辑
 *
 * [disabled] 是这首歌放不了的原因，由模组写给用户看
 */
@Parcelize
data class ModSongInfo(
    val artists: List<ModArtistLink> = emptyList(),
    val albumId: String? = null,
    val badges: List<ModBadge> = emptyList(),
    val disabled: String? = null
) : Parcelable {
    /** 什么都没写时不必存 */
    fun orNull(): ModSongInfo? = takeUnless { it == Empty }

    companion object {
        private val Empty = ModSongInfo()
    }
}

/** 能打开详情页的歌手，编号由模组自己定 */
@Parcelize
data class ModArtistLink(val id: String, val name: String) : Parcelable

/** 标题旁边的小标签，文字由模组定。[tone] 是主题里的颜色，认不出来时按普通的画 */
@Parcelize
data class ModBadge(val text: String, val tone: String? = null) : Parcelable
