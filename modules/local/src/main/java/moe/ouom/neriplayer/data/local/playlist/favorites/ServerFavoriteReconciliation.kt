package moe.ouom.neriplayer.data.local.playlist.favorites

/** 一台服务器的收藏同步记录，关掉同步时清除 */
internal data class ServerFavoriteRecord(
    /** 在服务器的喜欢列表里见过的歌，确认星标已经没有了才忘记 */
    val known: Set<String> = emptySet(),
    /** 用户在本机最后一次点的是喜欢还是取消，写到服务器后删除 */
    val taps: Map<String, Boolean> = emptyMap(),
    /** 服务器一次少了很多歌，本机先全部留着 */
    val held: Boolean = false
) {
    /** 应该有星标、服务器的列表 [remote] 里却没有的歌；用户自己取消的不算 */
    fun missingFrom(remote: Set<String>): Set<String> = known - taps.filterValues { !it }.keys - remote
}

/** 一次同步要做的事；[lost] 是服务器列表里不见了的歌，逐首向服务器核实过才能从本机移除或者忘记 */
internal data class ServerFavoritePlan(
    val addLocal: Set<String> = emptySet(),
    val lost: Set<String> = emptySet(),
    val star: Set<String> = emptySet(),
    val unstar: Set<String> = emptySet(),
    val held: Boolean = false
)

/**
 * 只有用户亲手取消过的歌才会取消服务器上的星标；本机少了歌但用户没有点过取消（例如其他设备同步过来的删除），两边都不动
 *
 * 服务器的列表可能不完整，那里不见了的歌只列为待核实。一次少了很多时分不清是用户取消的，还是服务器重建了数据库，
 * 全部留着；这个状态会一直保持到服务器什么都不缺为止，不会因为数量变少就开始删除。
 * 少了多少按服务器那边算，本机已经没有或重新点过喜欢的也算在内
 */
internal fun planServerFavorites(local: Set<String>, remote: Set<String>, record: ServerFavoriteRecord): ServerFavoritePlan {
    // 点过之后又被别处的改动盖过的不算数
    val liked = record.taps.filter { (id, liked) -> liked && id in local }.keys
    val unliked = record.taps.filter { (id, liked) -> !liked && id !in local }.keys
    val expected = record.known - unliked
    val lost = expected - remote
    val suspicious = lost.size > MAX_CHECKED_SONGS || lost.size >= MIN_HELD_SONGS && lost.size * 2 > expected.size
    val held = if (record.held) lost.isNotEmpty() else suspicious && ((lost intersect local) - liked).isNotEmpty()
    return ServerFavoritePlan(
        addLocal = remote - local - record.known - unliked,
        lost = if (held) emptySet() else lost - liked,
        star = local - remote - (record.known - liked),
        unstar = unliked,
        held = held
    )
}

// 只有一两首时，取消掉大半很正常
private const val MIN_HELD_SONGS = 3

// 每首都要单独向服务器核实；一首首取消的，很少在两次同步之间超过这个数
internal const val MAX_CHECKED_SONGS = 20
