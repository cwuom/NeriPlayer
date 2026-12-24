package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.runtime.ModStoppedException

internal class LikeChange(val id: String, val liked: Boolean, val told: Boolean)

/** [addLocal] 和 [removeLocal] 是要在应用里跟着改的 */
internal class LikeNews(val addLocal: Set<String>, val removeLocal: Set<String>, val ledger: LikeLedger)

/**
 * 一个平台账号和应用的收藏已经对上了哪些
 *
 * 只有两边都见过的歌（[shared]）才可能是在其中一边被取消的，和内置平台的做法一样。
 * [failed] 记着没告诉成的，以及当时想要的是喜欢还是不喜欢：说不定已经写进去了，也说不定没有
 */
@Serializable
internal data class LikeLedger(
    val account: String = "", val shared: Set<String> = emptySet(), val failed: Map<String, Boolean> = emptyMap(),
    /** 收藏太多时一次核对不完，下次从第几首接着来 */
    val next: Int = 0
) {
    /** 要告诉平台的变化。[resting] 是这次启动以后已经失败过的，不自己重试，用户改了主意才再送 */
    fun changes(local: Set<String>, resting: Map<String, Boolean>): List<LikeChange> {
        val added = local.filter { it !in shared || it in failed }.map { LikeChange(it, true, failed[it] == null) }
        val removed = (shared + failed.keys).filter { it !in local }.map { LikeChange(it, false, failed[it] == null) }
        return (added + removed).filter { resting[it.id] != it.liked }
    }

    fun done(change: LikeChange) =
        copy(shared = if (change.liked) shared + change.id else shared - change.id, failed = failed - change.id)

    /** 平台那边本来就没有的歌，取消没成功也没有关系 */
    fun missed(change: LikeChange) =
        copy(failed = if (change.liked || change.id in shared) failed + (change.id to change.liked) else failed - change.id)

    /** [answers] 是平台现在的样子，它没说的不在里面 */
    fun compare(answers: Map<String, Boolean>, local: Set<String>): LikeNews {
        val liked = answers.filterValues { it }.keys
        val gone = answers.keys - liked
        val agreed = (liked intersect local) + (gone - local)
        return LikeNews(
            addLocal = liked - local - shared - failed.keys,
            removeLocal = (gone intersect local intersect shared) - failed.keys,
            ledger = copy(shared = shared + (liked intersect local) - (gone - local), failed = failed - agreed)
        )
    }
}

internal interface LikePlatform {
    val modId: String
    suspend fun like(song: SongItem, liked: Boolean)

    /** 和 [songs] 一一对应，说不准的是 null */
    suspend fun liked(songs: List<SongItem>): List<Boolean?>
    fun note(message: String)
}

internal interface LikeBook {
    /** 没有记录时返回空的，读不出来时抛 IOException，两种情况不能混在一起 */
    suspend fun read(): LikeLedger
    suspend fun write(ledger: LikeLedger)
}

/** 一个账号的双向同步。调用的地方保证同一时间只做一件 */
internal class LikeSync(
    private val platform: LikePlatform, private val favorites: ModFavorites, private val book: LikeBook, private val tell: (IOException) -> Unit
) {
    private var loaded: LikeLedger? = null
    private val resting = HashMap<String, Boolean>()

    /** 上次核对以后刚写过的。平台的列表可能还没跟上，这时它说没有不能信，不然刚收藏的会被删掉 */
    private val written = HashSet<String>()
    private val seen = HashSet<String>()
    private var source: List<SongItem>? = null
    private var mine: Map<String, SongItem> = emptyMap()

    private fun ledger(): LikeLedger = checkNotNull(loaded)

    /** 记录读不出来时先不同步，下次再读。当成没有记录的话，早就喜欢了的歌会全部重新送一遍 */
    private suspend fun ready(): Boolean = loaded != null || quietly { loaded = book.read() }

    private suspend fun local(): Map<String, SongItem>? {
        val songs = favorites.current() ?: return null
        if (songs !== source) {
            mine = songs.mapNotNull { song -> songIdOf(song, platform.modId)?.let { it to song } }.toMap()
            source = songs
        }
        return mine
    }

    /** 把用户改了的告诉平台 */
    suspend fun push() {
        if (!ready()) return
        val changes = ledger().changes((local() ?: return).keys, resting).ifEmpty { return }
        val round = Round()
        try {
            for (change in changes) if (!round.send(change)) break
        } finally {
            withContext(NonCancellable) { record() }
            round.failure?.let(tell)
        }
    }

    /** 一轮里不管几首没成，只告诉用户一次 */
    private inner class Round {
        var failure: IOException? = null
            private set
        private var misses = 0

        /** 返回 false 时剩下的先不送 */
        suspend fun send(change: LikeChange): Boolean {
            val current = local() ?: return false
            // 前面的还在路上时，用户可能又改了主意
            if ((change.id in current) != change.liked) return true
            val error = attempt(change, current[change.id])
            if (error == null) misses = 0
            return error == null || goOn(change, error)
        }

        private suspend fun goOn(change: LikeChange, error: IOException): Boolean {
            if (error is LikesOffException) return false
            if (change.told) failure = failure ?: error
            if (concernsEverySong(error)) return false
            miss(change)
            return ++misses < MAX_MISSES
        }
    }

    private suspend fun attempt(change: LikeChange, song: SongItem?): IOException? = try {
        platform.like(song ?: bare(change.id), change.liked)
        settle(change)
        null
    } catch (error: IOException) {
        error
    }

    private suspend fun settle(change: LikeChange) {
        loaded = ledger().done(change)
        resting -= change.id
        written += change.id
    }

    private suspend fun miss(change: LikeChange) {
        loaded = ledger().missed(change)
        resting[change.id] = change.liked
    }

    /** 问平台收藏着的歌还在不在，后来在别处取消了的，应用里也拿掉。收藏很多时一次问一段，下次接着问。没问成时返回 false */
    suspend fun check(): Boolean {
        if (!ready()) return false
        val all = local() ?: return false
        val start = ledger().next.takeIf { it < all.size } ?: 0
        val ids = all.keys.drop(start).take(MAX_CHECKED)
        val songs = ids.map(all::getValue)
        return quietly {
            val answers = HashMap<String, Boolean>()
            songs.chunked(CHUNK).forEach { answers += ask(it) }
            val end = start + ids.size
            absorb(answers.filterNot { (id, liked) -> !liked && id in written }, songs, next = if (end < all.size) end else 0)
            // 还没轮到的要继续防着
            written.retainAll(all.keys - ids.toSet())
        }
    }

    /** 正在放的这首在平台那边是不是已经喜欢了。没问成或者中途切了歌的，下次放到时再问 */
    suspend fun look(song: SongItem) {
        val id = songIdOf(song, platform.modId)?.takeIf { it !in written } ?: return
        if (id in seen || !ready() || id in (local() ?: return)) return
        quietly {
            absorb(ask(listOf(song)), listOf(song), ledger().next)
            seen += id
        }
    }

    /** 没问成、应用里的收藏没改成，都只写进日志，下次再来 */
    private suspend fun quietly(work: suspend () -> Unit): Boolean = try {
        work()
        true
    } catch (error: IOException) {
        platform.note("liked: ${error.message}")
        false
    }

    private suspend fun ask(songs: List<SongItem>): Map<String, Boolean> {
        val answers = platform.liked(songs)
        // 数量对不上就不知道哪个是哪首的
        if (answers.size != songs.size) throw IOException("liked must return one answer for every song")
        return songs.indices.mapNotNull { index -> answers[index]?.let { songIdOf(songs[index], platform.modId).orEmpty() to it } }.toMap()
    }

    /** 先改应用里的收藏，确认改好了才记账。反过来的话，没改成的会被当成用户自己取消的 */
    private suspend fun absorb(answers: Map<String, Boolean>, songs: List<SongItem>, next: Int) {
        val news = ledger().compare(answers, (local() ?: return).keys)
        if (news.addLocal.isNotEmpty()) favorites.add(songs.filter { songIdOf(it, platform.modId) in news.addLocal })
        val removing = news.removeLocal.takeIf { it.size <= MAX_REMOVED }.orEmpty()
        if (removing.size < news.removeLocal.size) platform.note("liked: ${news.removeLocal.size} songs at once are gone, keeping them")
        if (removing.isNotEmpty()) favorites.remove(songs.filter { songIdOf(it, platform.modId) in removing })
        val now = (local() ?: return).keys
        loaded = news.ledger.run { copy(shared = shared + (news.addLocal intersect now) - (removing - now), next = next) }
        record()
    }

    /** 空间满了记不下来时，这次打开期间仍然照内存里的来，下次有变化再写 */
    private suspend fun record() = try {
        book.write(ledger())
    } catch (error: IOException) {
        platform.note("likes: ${error.message}")
    }

    /** 已经不在收藏里的歌只剩编号，取消喜欢有编号就够了 */
    private fun bare(id: String): SongItem {
        val ref = ModSongRef(platform.modId, id)
        return SongItem(ref.numericId, "", "", "", 0L, 0L, null, ref.mediaUri, channelId = ModSongRef.CHANNEL, audioId = ref.audioId)
    }

    private fun concernsEverySong(error: IOException): Boolean = error is ModStoppedException || error is ModDeniedException ||
        error is ModCallException && error.code == ModCallException.EXPIRED

    private companion object {
        const val CHUNK = 100
        const val MAX_CHECKED = 1_000

        /** 连着几首都没成功，多半是断网或者被限流，先停下 */
        const val MAX_MISSES = 3

        /** 一次说这么多首都不喜欢了，更像是模组出了错 */
        const val MAX_REMOVED = 20
    }
}
