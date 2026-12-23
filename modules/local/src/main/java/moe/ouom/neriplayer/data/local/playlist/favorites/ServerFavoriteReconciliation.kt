package moe.ouom.neriplayer.data.local.playlist.favorites

/** [held] 表示有一边突然少了很多歌，这部分没有跟着删 */
internal data class ServerFavoriteChanges(
    val addLocal: Set<String>,
    val removeLocal: Set<String>,
    val addRemote: Set<String>,
    val removeRemote: Set<String>,
    val held: Boolean = false
)

/**
 * 只有上次两边都有的歌，才可能是被其中一边取消的；其余只在一边出现的都算新加
 *
 * 一边一下子少了大半，分不清是用户清理了收藏，还是恢复了备份、重建了数据库，这时两边都保持原样，由用户决定
 */
internal fun planServerFavoriteChanges(
    local: Set<String>,
    remote: Set<String>,
    shared: Set<String>,
    rejected: Set<String> = emptySet(),
    unavailable: Set<String> = emptySet()
): ServerFavoriteChanges {
    val localOnly = local - remote
    val remoteOnly = remote - local
    val unstarred = (localOnly intersect shared) - unavailable
    val unliked = remoteOnly intersect shared
    val holdLocal = unstarred.size > MAX_CHECKED_SONGS || unstarred.isMostOf(shared)
    val holdRemote = unliked.isMostOf(shared)
    return ServerFavoriteChanges(
        addLocal = remoteOnly - shared,
        removeLocal = if (holdLocal) emptySet() else unstarred,
        addRemote = localOnly - shared - rejected,
        removeRemote = if (holdRemote) emptySet() else unliked,
        held = holdLocal || holdRemote
    )
}

private fun Set<String>.isMostOf(shared: Set<String>): Boolean = size >= MIN_HELD_SONGS && size * 2 > shared.size

// 只有一两首时，取消掉大半很正常
private const val MIN_HELD_SONGS = 3

// 从本机删除前要逐首向服务器确认，太多时不值得发这么多请求
private const val MAX_CHECKED_SONGS = 50
