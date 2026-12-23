package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.model.SongIdentity

/**
 * 本地歌单页先显示改动后的样子，等保存好的列表 [shown] 跟上了再重新同步
 *
 * 删除期间后台可能又加了歌，列表不会和预期的 [wanted] 一模一样，所以 [removed] 里的歌都不在了也算跟上
 */
internal fun isLocalPlaylistChangeShown(shown: List<SongIdentity>, wanted: List<SongIdentity>?, removed: Set<SongIdentity>): Boolean =
    shown == wanted || removed.isNotEmpty() && shown.none(removed::contains)
