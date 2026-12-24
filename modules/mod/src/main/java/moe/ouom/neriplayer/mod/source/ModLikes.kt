package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 应用里的「我喜欢的音乐」 */
interface ModFavorites {
    /** 读好以后才有第一个值，之后每改一次来一个 */
    val changes: Flow<Any?>

    /** 现在收藏着的歌。读不出来时是 null，不能当成一首都没有 */
    suspend fun current(): List<SongItem>?
    suspend fun add(songs: List<SongItem>)
    suspend fun remove(songs: List<SongItem>)
}

/**
 * 收藏一首模组平台的歌时，也在平台的账号里点喜欢，反过来也一样
 *
 * 用户为这个音源打开开关以后才做。[tell] 在没告诉成时调用，应用里的收藏不受影响
 */
class ModLikes(
    private val manager: ModManager, private val favorites: ModFavorites, private val now: () -> Long = System::currentTimeMillis,
    private val tell: (modId: String, error: IOException) -> Unit
) {
    private data class Account(val modId: String, val name: String, val asks: Boolean)

    /** 一直运行。没有哪个音源打开开关时不读收藏，也不跟播放 */
    suspend fun keep(playing: Flow<SongItem?>, visible: Flow<Boolean>) {
        manager.awaitLoaded()
        manager.mods.map { mods -> mods.mapNotNullTo(HashSet(), ::accountOf) }.distinctUntilChanged()
            .eachWhilePresent { follow(it, playing, visible) }
    }

    /**
     * 昵称、服务器都可能和另一个账号一样。认错了的话，那边没有的歌会从应用的收藏里拿掉，所以每次重新登录都从头对起：
     * 从头对只会往两边添，不会删
     */
    private fun accountOf(mod: InstalledMod): Account? = if (!mod.syncs(ModSync.Likes)) null else
        Account(mod.id, (listOf("${mod.signIn}", mod.accountName.orEmpty()) + mod.serverHosts).joinToString("\n"), mod.offers("liked"))

    private suspend fun follow(account: Account, playing: Flow<SongItem?>, visible: Flow<Boolean>) = coroutineScope {
        val sync = LikeSync(Platform(account.modId), favorites, Book(account)) { tell(account.modId, it) }
        val turn = Mutex()
        var ready = false
        launch {
            moments(visible).collect {
                // 先问清楚平台那边有哪些，已经喜欢了的就不用再送一遍
                turn.withLock { if (!account.asks || sync.check()) sync.push() }
                ready = true
            }
        }
        launch { favorites.changes.collect { turn.withLock { if (ready) sync.push() } } }
        if (account.asks) launch {
            playing.filterNotNull().distinctUntilChanged { old, new -> old.audioId == new.audioId }.collectLatest { song ->
                // 连着切歌时只问停下来的那一首
                delay(SETTLE_MILLIS)
                turn.withLock { sync.look(song) }
            }
        }
    }

    /** 打开开关、登录和应用启动时核对一次，之后回到前台时隔一阵再核对 */
    private fun moments(visible: Flow<Boolean>): Flow<Unit> = flow {
        var last = now()
        emit(Unit)
        visible.collect { shown ->
            if (!shown || now() - last < CHECK_MILLIS) return@collect
            last = now()
            emit(Unit)
        }
    }

    private inner class Platform(override val modId: String) : LikePlatform {
        private val calls = SourceCalls(manager)

        override suspend fun like(song: SongItem, liked: Boolean) {
            calls.ask(find(), "like", WRITE_MILLIS, quiet = true) {
                put("song", ModSongs.describe(song))
                put("liked", liked)
            }
        }

        override suspend fun liked(songs: List<SongItem>): List<Boolean?> {
            val answer = calls.ask(find(), "liked", quiet = true) { put("songs", buildJsonArray { songs.forEach { add(ModSongs.describe(it)) } }) }
            return listIn(answer, songs.size).map { (it as? JsonPrimitive)?.booleanOrNull }
        }

        override fun note(message: String) = manager.logs.append(modId, 'w', message)

        /** 排到这一首的时候用户可能刚关掉开关 */
        private fun find(): InstalledMod =
            manager.find(modId)?.takeIf { it.syncs(ModSync.Likes) } ?: throw LikesOffException()
    }

    private inner class Book(private val account: Account) : LikeBook {
        /** 换了账号就从头对起 */
        override suspend fun read(): LikeLedger = try {
            json.decodeFromJsonElement<LikeLedger>(manager.readLikes(account.modId)).takeIf { it.account == account.name }
        } catch (_: SerializationException) {
            null
        } ?: LikeLedger(account.name)

        override suspend fun write(ledger: LikeLedger) = manager.writeLikes(account.modId, json.encodeToJsonElement(ledger).jsonObject)
    }

    private companion object {
        const val SETTLE_MILLIS = 2_000L
        const val CHECK_MILLIS = 30 * 60 * 1_000L
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** 开关关掉了或者退出了登录，剩下的不用再送 */
internal class LikesOffException : IOException("syncing likes is off")

/** 集合里的每一项各跑各的，去掉的才停下，其余的不受影响 */
private suspend fun <T> Flow<Set<T>>.eachWhilePresent(action: suspend (T) -> Unit) = coroutineScope {
    val running = HashMap<T, Job>()
    collect { wanted ->
        (running.keys - wanted).forEach { running.remove(it)?.cancel() }
        (wanted - running.keys).forEach { running[it] = launch { action(it) } }
    }
}

internal fun songIdOf(song: SongItem, modId: String): String? = ModSongRef.from(song)?.takeIf { it.modId == modId }?.songId
