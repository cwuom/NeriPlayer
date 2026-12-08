package moe.ouom.neriplayer.data.local.playlist.favorites

internal data class NeteaseFavoriteChanges(
    val addLocal: Set<Long>,
    val removeLocal: Set<Long>,
    val addRemote: Set<Long>,
    val removeRemote: Set<Long>
)

internal fun planNeteaseFavoriteChanges(
    local: Set<Long>,
    remote: Set<Long>,
    previouslyShared: Set<Long>
): NeteaseFavoriteChanges {
    val localOnly = local - remote
    val remoteOnly = remote - local
    // Only an ID observed on both sides can have been removed from one side.
    return NeteaseFavoriteChanges(
        addLocal = remoteOnly - previouslyShared,
        removeLocal = localOnly intersect previouslyShared,
        addRemote = localOnly - previouslyShared,
        removeRemote = remoteOnly intersect previouslyShared
    )
}
