package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

/**
 * 本地歌单页先显示改动后的样子，等保存好的列表 [shown] 跟上了再重新同步
 *
 * 删除期间后台可能又加了歌，列表不会和预期的 [wanted] 一模一样，所以 [removed] 里的歌都不在了也算跟上
 */
internal fun isLocalPlaylistChangeShown(shown: List<SongIdentity>, wanted: List<SongIdentity>?, removed: Set<SongIdentity>): Boolean =
    shown == wanted || removed.isNotEmpty() && shown.none(removed::contains)

/**
 * 拖动时后台可能加了歌、删了歌，也可能没保存成功，保存的顺序就等不到和预期的一模一样
 *
 * 所以 [wanted] 写完（[written]）以后，页面拿到的 [shown] 已经是最新的 [latest] 就算跟上了
 */
internal fun isLocalPlaylistReorderSettled(
    wanted: List<SongIdentity>?,
    written: List<SongIdentity>?,
    shown: List<SongItem>,
    latest: List<SongItem>?
): Boolean = wanted != null && wanted === written && shown == latest
