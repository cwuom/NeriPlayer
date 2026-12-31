package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.NeteaseAnswer
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistAddOutcome
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistBatchAddResult
import moe.ouom.neriplayer.platform.netease.playlist.addNeteasePlaylistSongIdsInBatches

/** 一次红心同步的结果。[skipped] 是网易云不收的，[pending] 是被限流、留到下次的 */
data class LikesReport(val added: Int, val removed: Int, val skipped: Int, val pending: Int, val reason: String)

/** 把一批歌加进网易云歌单的结果 */
data class CopyReport(val total: Int, val added: Int, val existing: Int, val unsupported: Int, val failed: Int, val reason: String)

/** [added] 是新点亮的，[failed] 首没点成 */
internal class CloudHearts(val added: List<Long> = emptyList(), val failed: Int = 0, val reason: String = "")

internal class LikesPlan(val addLocal: Set<Long>, val removeLocal: Set<Long>, val addRemote: Set<Long>, val removeRemote: Set<Long>)

/**
 * [shared] 是上次两边都有的。只有两边都有过的歌，少了一边才算是被取消的，否则是另一边还没加。
 *
 * [episodes] 是本机收藏里的播客单集，只看本机：不往网易云加，网易云没有也不动本机
 */
internal fun planLikes(local: Set<Long>, remote: Set<Long>, shared: Set<Long>, episodes: Set<Long> = emptySet()): LikesPlan = LikesPlan(
    addLocal = remote - local - shared,
    removeLocal = ((local - remote) intersect shared) - episodes,
    addRemote = local - remote - shared - episodes,
    removeRemote = (remote - local) intersect shared
)

/** 限流或服务暂时不可用，等一下再试；-1 是没有拿到能用的响应 */
private val TRANSIENT = setOf(-1, -444, -445, -446, -447, -448, -449, -460, -461, -462, 405, 406, 408, 415, 416, 429, 503)

/** 登录失效的几种写法。共用的批量规则只认 301，别的会被拆成一首首再试 */
private val SIGNED_OUT = setOf(301, 302, 50_000_005)

internal fun NeteaseAnswer.toOutcome(): NeteasePlaylistAddOutcome = when {
    code == 200 -> NeteasePlaylistAddOutcome.Ok
    code in SIGNED_OUT -> NeteasePlaylistAddOutcome.Rejected(301, message)
    code in TRANSIENT -> NeteasePlaylistAddOutcome.Transient(code, message)
    else -> NeteasePlaylistAddOutcome.Rejected(code, message)
}

/**
 * 本机“我喜欢的音乐”和网易云红心歌单互相保持一致，以及把歌加进网易云歌单。
 *
 * 每件事从头到尾只认开始时的那次登录，中途换了账号就停下，不会按旧账号的结果去改新账号
 */
class NeteaseLikes internal constructor(
    private val library: LibraryStore,
    private val netease: NeteaseApi,
    private val cloud: NeteaseLibrary,
    private val login: () -> NeteaseLogin?,
    private val likedPlaylist: suspend (NeteaseLogin) -> String,
    /** 现在收藏到哪里，同步到一半、点的红心还在排队时都可能改掉 */
    private val target: () -> FavoriteTarget = { FavoriteTarget.BOTH },
    /** 用户刚点过、还没办完的红心 */
    private val unsettled: () -> Set<Long> = { emptySet() },
    private val onChange: suspend () -> Unit
) {
    private val mutex = Mutex()

    /** 账号里的喜欢歌单在这里改过几次。只动了本机收藏的不算 */
    internal val cloudEdits = MutableStateFlow(0)

    private fun noteCloudEdit() = cloudEdits.update { it + 1 }

    /** 这次打开以后由同步传过、那边原来没有的歌，按账号分开，没等到回答的也算。撤销批量收藏时只取消这些 */
    private val uploaded = MutableStateFlow<Map<Long, Set<Long>>>(emptyMap())

    /** 批量收藏之前本机已经取消、还没告诉网易云的歌。撤销那次收藏以后仍要去取消 */
    private val unsent = MutableStateFlow<Map<Long, Set<Long>>>(emptyMap())

    /** 网易云明确不收的，只有手动同步时才再试。[refusedBy] 是当时的账号，换了人就不算 */
    private var refused = emptySet<Long>()
    private var refusedBy: Long? = null

    private fun requireLogin(): NeteaseLogin = login() ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "netease login needed")

    /** [owner] 是点红心时登录着的人，排到它时换了人就算了 */
    private fun requireLogin(owner: Long?): NeteaseLogin = requireLogin().also {
        if (owner != null && it.userId != owner) throw CancellationException("the netease account changed since the tap")
    }

    private fun requireSameAccount(started: NeteaseLogin) {
        if (login()?.userId != started.userId) throw NeriException(ErrorKind.LOGIN_REQUIRED, "the netease account changed during the sync")
    }

    /** 联网的这段时间里换了账号、退出了，或者不再要两边一致，就不能再动本机的收藏 */
    private fun requireStillWanted(started: NeteaseLogin) {
        requireSameAccount(started)
        if (target() != FavoriteTarget.BOTH) throw CancellationException("hearts are no longer mirrored")
    }

    /** 改网易云之前都问一次：排队、等网络的工夫里可能改成了只收藏到本机 */
    private fun requireSentToNetease() {
        if (target() == FavoriteTarget.LOCAL) throw CancellationException("hearts stay on this device now")
    }

    private suspend fun likedIds(login: NeteaseLogin): List<Long> = cloud.likedIds(login.userId, login.session)

    @Throws(NeriException::class, CancellationException::class)
    suspend fun sync(retrySkipped: Boolean): LikesReport = guarded { mutex.withLock { withContext(Dispatchers.Default) { reconcile(requireLogin(), retrySkipped) } } }

    /** 只收藏到网易云时，红心以网易云账号里的为准。换了账号要重新读 */
    private var cloudOnly: Pair<Long, Set<Long>>? = null

    /** 只收藏到网易云时单独点亮过、还没在名单里见到的歌，后面是当时的账号 */
    private var justLit: Pair<Long, Set<Long>>? = null

    private fun justLit(user: Long): Set<Long> = justLit?.takeIf { it.first == user }?.second.orEmpty()

    /** 网易云账号里喜欢的歌，还没读到时为空 */
    internal fun cloudKeys(): Set<String> = cloudOnly?.takeIf { it.first == login()?.userId }?.second?.mapTo(HashSet()) { "netease:$it" }.orEmpty()

    @Throws(NeriException::class, CancellationException::class)
    suspend fun loadCloud() = guarded {
        mutex.withLock {
            val login = requireLogin()
            val listed = withContext(Dispatchers.Default) { likedIds(login).toSet() }
            justLit = login.userId to justLit(login.userId) - listed
            cloudOnly = login.userId to withContext(Dispatchers.Default) { finishWithdrawals(login, listed) }
        }
        onChange()
    }

    /** 接着取消 [withdraw] 没取消成的，返回账号里还剩的。两边同步时由 [reconcile] 一起做 */
    private suspend fun finishWithdrawals(login: NeteaseLogin, liked: Set<Long>): Set<Long> {
        val marked = withdrawn(login.userId)
        if (marked.isEmpty() || liked.isEmpty()) return liked
        val left = liked.toHashSet()
        val due = (marked intersect liked) - library.neteaseFavorites().keys
        unlike(login, due, isDue = {
            requireSameAccount(login)
            requireSentToNetease()
            it !in unsettled()
        }) { left -= it }
        if (left.size < liked.size) noteCloudEdit()
        saveWithdrawn(login.userId, due intersect left)
        dropAccepted(login.userId, liked - left)
        return left
    }

    /** 逐首取消网易云的红心，动手之前都问一遍 [isDue]，取消一首叫一次 [onDone]。返回被拒的；被限流时就停下 */
    private suspend fun unlike(login: NeteaseLogin, ids: Set<Long>, isDue: (Long) -> Boolean, onDone: (Long) -> Unit): Set<Long> {
        val rejected = HashSet<Long>()
        for (id in ids) {
            if (!isDue(id)) continue
            try {
                netease.setLiked(id.toString(), false, login.session)
                onDone(id)
            } catch (error: NeriException) {
                when (error.kind) {
                    ErrorKind.LOGIN_REQUIRED -> throw error
                    ErrorKind.BAD_RESPONSE, ErrorKind.UNAVAILABLE -> rejected += id
                    else -> break
                }
            }
        }
        return rejected
    }

    internal suspend fun setCloudOnly(songId: Long, liked: Boolean, owner: Long? = null) {
        mutex.withLock {
            val login = requireLogin(owner)
            // 启动时可能没读成。不先补上，改完以后界面上的红心会按空名单全灭掉
            val ids = cloudOnly?.takeIf { it.first == login.userId }?.second ?: withContext(Dispatchers.Default) { likedIds(login).toHashSet() }
            requireSentToNetease()
            netease.setLiked(songId.toString(), liked, login.session)
            cloudOnly = login.userId to if (liked) ids + songId else ids - songId
            justLit = login.userId to justLit(login.userId).let { if (liked && songId !in ids) it + songId else it - songId }
            if (liked) forgetCancels(login.userId, setOf(songId)) else dropAccepted(login.userId, setOf(songId))
            noteCloudEdit()
        }
        onChange()
    }

    /** 一次点亮很多首，账号里已经有的不算。有没有生效以重新读到的为准 */
    internal suspend fun likeAllCloudOnly(ids: List<Long>, owner: Long?): CloudHearts {
        val hearts = mutex.withLock {
            val login = requireLogin(owner)
            withContext(Dispatchers.Default) {
                val before = likedIds(login).toHashSet()
                val missing = ids.filter { it !in before }
                forgetCancels(login.userId, ids.toSet() - missing.toSet())
                val result = if (missing.isEmpty()) null else add(login, likedPlaylist(login), missing, isLiked = true, onAdded = { forgetCancels(login.userId, it) }) { requireSentToNetease() }
                val now = if (result == null) before else likedIds(login).toHashSet()
                // 没等到答复、其实已经点亮了的
                forgetCancels(login.userId, missing.filterTo(HashSet(), now::contains))
                cloudOnly = login.userId to now
                // 名单更新得慢，刚单独点亮的这时才列出来，不算这一批的。以前读到过、别处又取消了的要算
                val known = justLit(login.userId) - before
                justLit = login.userId to known - now
                if (now != before) noteCloudEdit()
                val refused = result?.rejections.orEmpty().filterValues { it.interruptedBy == null }.keys
                CloudHearts(missing.filter { it in now && it !in known && it !in refused }, missing.count { it !in now }, result?.rejections?.values?.firstOrNull()?.reason.orEmpty())
            }
        }
        onChange()
        return hearts
    }

    internal suspend fun unlikeAllCloudOnly(ids: Collection<Long>, owner: Long?) {
        val isDone = mutex.withLock {
            val login = requireLogin(owner)
            withContext(Dispatchers.Default) {
                val before = likedIds(login).toHashSet()
                val left = before.toHashSet()
                unlike(login, ids.filterTo(LinkedHashSet(), left::contains), isDue = { it !in unsettled() }) { left -= it }
                if (left != before) noteCloudEdit()
                cloudOnly = login.userId to left
                ids.none(left::contains)
            }
        }
        onChange()
        if (!isDone) throw NeriException(ErrorKind.RATE_LIMITED, "some hearts could not be taken back")
    }

    /**
     * 撤销批量收藏以后，下次同步时把那一批传上去的从网易云取消。只留记号，不联网。
     * 没传过的不动：那边要是有，就是原来就有的，或者别的设备点亮的。收藏之前就等着取消的，接着等
     */
    internal suspend fun withdrawLater(ids: Set<Long>, owner: Long?) = mutex.withLock {
        val user = login()?.userId?.takeIf { it == owner } ?: return@withLock
        saveWithdrawn(user, withdrawn(user) + (ids intersect uploaded.value[user].orEmpty() + unsent.value[user].orEmpty()))
        saveShared(user, shared(user) - ids)
    }

    /** 又在网易云点亮了，以前在本机取消过、等着从网易云取消的都不算数了 */
    private suspend fun forgetCancels(user: Long, ids: Set<Long>) {
        val marked = withdrawn(user)
        if (marked.any(ids::contains)) saveWithdrawn(user, marked - ids)
        val shared = shared(user)
        val cancelled = (shared intersect ids) - library.neteaseFavorites().keys
        if (cancelled.isNotEmpty()) saveShared(user, shared - cancelled)
        dropAccepted(user, ids)
    }

    /** 以前收下了还没在名单里见到的，这时已经又点过，不能再照那次的来 */
    private suspend fun dropAccepted(user: Long, ids: Set<Long>) {
        val waiting = accepted(user)
        if (waiting.any(ids::contains)) saveAccepted(user, waiting - ids)
    }

    /** 这几首马上要批量收藏到本机。以前传过的不算这一批传的，断网时取消过、还没告诉网易云的先记下 */
    internal suspend fun prepareBatch(ids: Set<Long>, owner: Long) {
        uploaded.update { it + (owner to it[owner].orEmpty() - ids) }
        val waiting = ids intersect (shared(owner) + withdrawn(owner))
        unsent.update { it + (owner to it[owner].orEmpty() - ids + waiting) }
    }

    /** 刚批量收藏到本机。断网时取消过的留着记号，不去掉的话下次同步会当成网易云那边取消的 */
    internal suspend fun relight(ids: Set<Long>, owner: Long) {
        // 记号很少见，先看一眼，免得为它等一次正在进行的同步
        if (shared(owner).none(ids::contains)) return
        mutex.withLock { saveShared(owner, shared(owner) - ids) }
    }

    /** 只改网易云那边。没改成时留下记号，下次同步会补上 */
    internal suspend fun setLiked(songId: Long, liked: Boolean, owner: Long? = null) = mutex.withLock {
        val login = requireLogin(owner)
        val user = login.userId
        // 断网时取消了又点亮，先前留的记号要去掉，不然下次同步会当成网易云那边取消的
        saveShared(user, if (liked) shared(user) - songId else shared(user) + songId)
        if (target() == FavoriteTarget.LOCAL) return@withLock
        netease.setLiked(songId.toString(), liked, login.session)
        noteCloudEdit()
        // 收下了不等于已经在名单里，这时就算成两边都有的话，下次没读到它会把本机的删掉
        val isListed = liked && isListed(login, songId)
        saveShared(user, if (isListed) shared(user) + songId else shared(user) - songId)
        saveAccepted(user, accepted(user).let { if (liked && !isListed) it + songId else it - songId })
        refused -= songId
    }

    /** 读不到不算没收藏成，留给下次同步确认 */
    private suspend fun isListed(login: NeteaseLogin, songId: Long): Boolean = try {
        songId in likedIds(login)
    } catch (error: NeriException) {
        false
    }

    /**
     * 本机取消了一期播客的红心，以前发到网易云的那份跟着取消。没见过网易云有它就不联网。
     *
     * 先留下记号：网易云其实有、或者没取消成的，下次同步会接着取消，不会又拉回本机。又点亮了的，记号不算数。
     * 记号不算进 [shared]，原来在里面的也移出来：攒多了以后，网易云真的一首都没有时会被当成读错
     */
    internal suspend fun withdraw(songId: Long, owner: Long? = null) {
        mutex.withLock {
            val login = login()?.takeIf { owner == null || it.userId == owner } ?: return
            val user = login.userId
            val shared = shared(user)
            saveWithdrawn(user, withdrawn(user) + songId)
            saveShared(user, shared - songId)
            val cloud = cloudOnly?.takeIf { it.first == user }?.second.orEmpty()
            if (songId !in shared && songId !in cloud || target() == FavoriteTarget.LOCAL) return
            netease.setLiked(songId.toString(), false, login.session)
            noteCloudEdit()
            saveWithdrawn(user, withdrawn(user) - songId)
            dropAccepted(user, setOf(songId))
            if (songId in cloud) cloudOnly = user to cloud - songId
        }
        onChange()
    }

    private suspend fun reconcile(login: NeteaseLogin, retrySkipped: Boolean): LikesReport {
        val user = login.userId
        val favorites = library.neteaseFavorites()
        val local = favorites.keys
        val shared = shared(user).toMutableSet()
        val withdrawn = withdrawn(user)
        var remote = likedIds(login)
        // 接口偶尔回空表，当真的话会把本机收藏全清掉。只有几首时可能真是一首首取消的，隔一会儿再问一次
        if (remote.isEmpty() && shared.isNotEmpty()) {
            if (shared.size <= EMPTY_LIMIT) {
                delay(EMPTY_RETRY_MS)
                remote = likedIds(login)
            }
            if (remote.isEmpty() && shared.size > EMPTY_LIMIT) throw NeriException(ErrorKind.BAD_RESPONSE, "liked list came back empty")
        }
        // 见到以前收下的了。这期间本机又取消了的，接着去网易云取消
        val arrivals = accepted(user) intersect remote.toSet()
        shared += arrivals
        if (arrivals.isNotEmpty()) saveAccepted(user, accepted(user) - arrivals)
        val plan = planLikes(local, remote.toSet(), shared + (withdrawn - local), episodes = favorites.filterValues { it }.keys)
        val ignored = if (retrySkipped || refusedBy != user) emptySet() else refused
        val skipped = HashSet<Long>()
        val pending = HashSet<Long>()
        var reason = ""
        val confirmed = remote.toHashSet()
        try {
            // 下架的歌查不到信息，跳过它们，不影响其他的
            val wanted = remote.filter { it in plan.addLocal && it !in ignored }
            val songs = wanted.chunked(DETAIL_BATCH).flatMap { netease.songDetails(it) }
            skipped += wanted - songs.mapNotNullTo(HashSet()) { it.id.toLongOrNull() }
            requireStillWanted(login)
            // 等网络的工夫又点过的不碰，它们排在后面，自己会把两边改成最后点的样子
            val tapped = unsettled()
            val arrived = songs.filter { it.id.toLongOrNull() !in tapped }
            val gone = plan.removeLocal - tapped
            if (arrived.isNotEmpty()) library.addToPlaylist(FAVORITES_ID, arrived)
            if (gone.isNotEmpty()) library.removeFromPlaylist(FAVORITES_ID, gone.map { "netease:$it" })

            val uploads = (plan.addRemote - ignored - unsettled()).toList()
            var isThrottled = false
            if (uploads.isNotEmpty()) {
                requireStillWanted(login)
                // 收下了、名单里还没有的，见到了才算。这期间撤销了的，那时接着取消
                val result = add(login, likedPlaylist(login), uploads, isLiked = true, onAdded = { saveAccepted(user, accepted(user) + it) }) { batch ->
                    requireStillWanted(login)
                    // 发之前就记下：超时或者半路被打断的，那边可能已经收下了，等回答再记就漏了
                    uploaded.update { it + (user to it[user].orEmpty() + batch) }
                }
                // 不是网易云不收这些歌，不能记成被拒的，不然同一个人重新登录以后也不再传
                if (result.rejections.values.any { it.code in SIGNED_OUT }) throw NeriException(ErrorKind.LOGIN_REQUIRED, "netease login expired during the sync")
                requireStillWanted(login)
                // 以重新读到的为准：没生效的歌一旦记成两边都有，下次会把本机收藏当成已取消而删掉
                val now = likedIds(login).toHashSet()
                confirmed += uploads.filter(now::contains)
                // 传的工夫里才出现的留到下次，那时才认得出本机后来取消了哪些
                saveAccepted(user, accepted(user) - confirmed)
                val missing = uploads.filter { it !in now }
                val rejected = missing.filter { id -> result.rejections[id]?.interruptedBy == null && id in result.rejections }
                val unanswered = missing.filter { it in result.failedIds && it !in rejected }
                skipped += missing - unanswered.toSet()
                pending += unanswered
                reason = rejected.firstNotNullOfOrNull { result.rejections[it]?.reason }.orEmpty()
                isThrottled = unanswered.isNotEmpty()
            }
            // 上传要好一会儿，这期间又点亮的不取消
            val unwanted = plan.removeRemote - library.neteaseFavorites().keys
            if (!isThrottled) skipped += unlike(login, unwanted, isDue = {
                requireStillWanted(login)
                it !in unsettled()
            }) { id ->
                confirmed -= id
                shared -= id
            }
            pending += (unwanted intersect confirmed) - skipped - unsettled()
        } finally {
            withContext(NonCancellable) {
                if (confirmed != remote.toSet()) noteCloudEdit()
                val now = library.neteaseFavorites()
                // 单集在网易云取消以后仍留在本机，不再算两边都有，不然越攒越多，会挡住上面对空表的判断
                saveShared(user, (shared intersect (now.filterValues { !it }.keys + confirmed)) + (now.keys intersect confirmed))
                // 读到空表时说不准是真是假，先留着
                saveWithdrawn(user, (if (remote.isEmpty()) withdrawn else withdrawn intersect confirmed) - now.keys)
                refused = ignored + skipped
                refusedBy = user
                onChange()
            }
        }
        return LikesReport(
            added = plan.addLocal.size + plan.addRemote.size - (skipped + pending).count { it in plan.addLocal || it in plan.addRemote } - ignored.count { it in plan.addLocal || it in plan.addRemote },
            removed = plan.removeLocal.size + plan.removeRemote.count { it !in confirmed },
            skipped = skipped.size, pending = pending.size, reason = reason
        )
    }

    /** 自己建的歌单，别人的收藏来也不能往里加 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun ownPlaylists(): List<CollectionRef> = guarded { withContext(Dispatchers.Default) { cloud.ownPlaylists(requireLogin().userId) } }

    /** [playlistId] 为空时加进“我喜欢的音乐” */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun addSongs(songs: List<Song>, playlistId: String): CopyReport = guarded {
        withContext(Dispatchers.Default) {
            val login = requireLogin()
            val episodes = library.episodesIn(songs)
            val ids = songs.filter { it.fitsNeteasePlaylist && it.key !in episodes }.mapNotNull { it.id.toLongOrNull() }.distinct()
            // 和同步错开：点亮了、以前取消的记号还没去掉时，同步会又去取消它
            if (playlistId.isEmpty()) mutex.withLock { copy(login, songs.size, ids, likedPlaylist(login), isLiked = true) }
            else copy(login, songs.size, ids, playlistId, isLiked = false)
        }
    }

    private suspend fun copy(login: NeteaseLogin, total: Int, ids: List<Long>, target: String, isLiked: Boolean): CopyReport {
        val existing = if (ids.isEmpty()) emptySet() else cloud.trackIds(target).toHashSet()
        // 确定点亮了的才不再取消。没读到、没加成的，以前取消过的接着取消
        val onAdded: suspend (Set<Long>) -> Unit = { if (isLiked) forgetCancels(login.userId, it) }
        onAdded(ids.filterTo(HashSet(), existing::contains))
        val missing = ids.filter { it !in existing }
        val result = if (missing.isEmpty()) null else add(login, target, missing, isLiked, onAdded)
        return CopyReport(
            total = total, added = result?.addedIds?.size ?: 0, existing = ids.size - missing.size, unsupported = total - ids.size,
            failed = result?.failedIds?.size ?: 0, reason = result?.rejections?.values?.firstOrNull()?.reason.orEmpty()
        )
    }

    /**
     * 每次要发给网易云之前先把那一批交给 [check]，不该再发时由它抛出。
     * 网易云每收下一批就叫一次 [onAdded]：后面的可能被打断，等全部传完再记的话，这几批就没人知道了
     */
    private suspend fun add(
        login: NeteaseLogin, playlistId: String, ids: List<Long>, isLiked: Boolean, onAdded: suspend (Set<Long>) -> Unit, check: (List<Long>) -> Unit = {}
    ): NeteasePlaylistBatchAddResult {
        var signedOut: NeteasePlaylistAddOutcome.Rejected? = null
        return addNeteasePlaylistSongIdsInBatches(ids, BATCH, pause = {}, stopWhenSongThrottled = true) { batch ->
            // 登录已经失效，剩下的几批问了也一样
            signedOut?.let { return@addNeteasePlaylistSongIdsInBatches it }
            check(batch)
            var outcome = cloud.addTracks(playlistId, batch, login.session).toOutcome()
            // 单首被拒时换红心接口再试一次，它不要网页校验
            val refusal = outcome as? NeteasePlaylistAddOutcome.Rejected
            if (isLiked && batch.size == 1 && refusal?.code == NEEDS_VERIFICATION) {
                check(batch)
                val liked = cloud.like(batch.single(), login.session).toOutcome()
                outcome = if (liked is NeteasePlaylistAddOutcome.Transient) refusal.copy(interruptedBy = liked) else liked
            }
            // 共用的批量规则里等待是阻塞的，这边在返回前自己等
            if (outcome is NeteasePlaylistAddOutcome.Transient) delay(RETRY_MS)
            signedOut = (outcome as? NeteasePlaylistAddOutcome.Rejected)?.takeIf { it.code in SIGNED_OUT }
            if (outcome is NeteasePlaylistAddOutcome.Ok) withContext(NonCancellable) { onAdded(batch.toSet()) }
            outcome
        }
    }

    private suspend fun shared(user: Long): Set<Long> = ids("$KEY_SHARED$user")

    private suspend fun saveShared(user: Long, ids: Set<Long>) = library.setValue("$KEY_SHARED$user", ids.joinToString(","))

    /** 本机取消了、网易云可能还留着的播客单集 */
    private suspend fun withdrawn(user: Long): Set<Long> = ids("$KEY_WITHDRAWN$user")

    private suspend fun saveWithdrawn(user: Long, ids: Set<Long>) = library.setValue("$KEY_WITHDRAWN$user", ids.joinToString(","))

    /** 点赞的请求已经收下、还没在账号的名单里见到的歌。见到了才算两边都有。重开以后也要记得，不然这期间在本机取消的会被拉回来 */
    private suspend fun accepted(user: Long): Set<Long> = ids("$KEY_ACCEPTED$user")

    private suspend fun saveAccepted(user: Long, ids: Set<Long>) = library.setValue("$KEY_ACCEPTED$user", ids.joinToString(","))

    private suspend fun ids(name: String): Set<Long> = library.value(name)?.split(',')?.mapNotNullTo(HashSet()) { it.toLongOrNull() }.orEmpty()

    private companion object {
        const val KEY_SHARED = "netease_shared_likes_"
        const val KEY_WITHDRAWN = "netease_withdrawn_likes_"
        const val KEY_ACCEPTED = "netease_accepted_likes_"
        const val BATCH = 50
        const val DETAIL_BATCH = 500
        const val EMPTY_LIMIT = 20
        const val EMPTY_RETRY_MS = 3_000L
        const val RETRY_MS = 2_000L
        const val NEEDS_VERIFICATION = 524
    }
}
