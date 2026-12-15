package moe.ouom.neriplayer.platform.netease.playmode

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.json.JSONObject

private const val TAG = "NeteasePlaymode"

/** 同一首歌 30 秒内重复触发心动模式时复用上一次结果，避免连点打爆接口。 */
private const val CACHE_TTL_MS = 30_000L

/** 缓存只服务于连续切歌的短窗口，超过这个条数按插入顺序淘汰最旧的。 */
private const val MAX_CACHE_ENTRIES = 8

/** 接口单次最多返回的歌曲数（客户端校验上限）。 */
private const val BATCH_PAGE_SIZE = 10

/** 一次批量取歌最多发几次请求：接口可能每次只给几首，不能为凑满数量无限请求。 */
private const val MAX_BATCH_ROUNDS = 6
/**
 * 心动模式数据层。
 *
 * 只负责「拿到下一首推荐歌曲」，不含任何播放器/队列逻辑。
 * 未登录（code=301）、无红心歌单、接口异常等所有情况一律返回 null，
 * 由调用方按原队列继续播放，绝不把错误抛给 UI。
 */
class NeteasePlaymodeIntelligenceRepository internal constructor(
    private val api: NeteasePlaymodeIntelligenceApi,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    /** 生产入口：直接包装真实客户端。 */
    constructor(client: NeteaseClient) : this(NeteaseClientPlaymodeIntelligenceApi(client))

    private data class CacheEntry(val song: SongItem, val fetchedAtMs: Long)

    /**
     * 缓存键带上账号，避免换号后串号。
     *
     * 只能按「账号 + 歌曲」定位：同一个人 30 秒内重复触发同一首歌才该复用，
     * 而不同账号对同一首歌的个性化推荐完全不同。用 data class 而不是 `Pair`，
     * 因为本模块的依赖边界禁止出现 `kotlin.TuplesKt`。
     */
    private data class CacheKey(val userId: Long, val songId: Long)

    private val cacheLock = Any()
    private val cache = LinkedHashMap<CacheKey, CacheEntry>()

    /**
     * 红心歌单 id 的账号级缓存，见 [resolveLikedPlaylistId]。
     *
     * 这里刻意不用 `Pair`：本模块的依赖边界检查（`tools_pub/quality/domain_dependencies.py`）
     * 禁止出现 `kotlin.TuplesKt`，所以拆成两个 Long 字段。
     */
    private val likedPlaylistLock = Any()
    private var likedPlaylistOwnerId: Long = -1L
    private var likedPlaylistCachedId: Long = -1L

    /** 未登录时上层可先判断，避免无谓请求。 */
    fun isLoggedIn(): Boolean = api.hasLogin()

    /**
     * [isLoggedIn] 的别名：上层按「官方通道是否可用」语义调用时用这个名字。
     *
     * 只有登录态（MUSIC_U）就绪才可能拿到红心歌单 id，因此二者等价。
     */
    fun isOfficialAvailable(): Boolean = api.hasLogin()

    /**
     * 返回 null 表示「本次无法给出官方推荐」，调用方静默降级。
     *
     * 不会抛异常（取消除外），也不会把接口错误暴露给用户。
     *
     * [bypassCache] 供「命中不喜欢名单后重试」使用：第一次拿到的结果刚被写进 30 秒缓存，
     * 不绕过缓存的话后面几次「重试」都是原地读缓存，等于没重试。
     */
    suspend fun fetchNextSong(currentSongId: Long, bypassCache: Boolean = false): SongItem? {
        if (currentSongId <= 0L) return null
        val userId = api.currentUserId()
        if (!bypassCache) cachedSong(userId, currentSongId)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching { load(currentSongId, userId) }
                .getOrElse { error ->
                    // 取消必须向上传播，否则切歌时的旧请求会污染新歌状态
                    if (error is CancellationException) throw error
                    NPLogger.w(TAG, "获取心动模式推荐失败: songId=$currentSongId", error)
                    null
                }
        }
    }

    /** [fetchNextSong] 的别名：与 [isOfficialAvailable] 配对，供上层统一命名使用。 */
    suspend fun nextSong(songId: Long): SongItem? = fetchNextSong(songId)

    /**
     * 一次取一批心动推荐，供开启心动模式时整段填进队列。
     *
     * 接口单次最多给 [BATCH_PAGE_SIZE] 首，优先用最近发现的歌曲继续请求，每首歌最多作为一次起点
     * 凑够 [limit] 首、用完待选起点或请求满 [MAX_BATCH_ROUNDS] 次就停止
     * [accept] 由调用方过滤掉不该进队列的歌（已在队列里、被标记不喜欢），过滤后仍按接口顺序。
     * 与 [fetchNextSong] 一样从不抛异常（取消除外），失败时返回已经拿到的部分。
     */
    suspend fun fetchSongBatch(
        seedSongId: Long,
        limit: Int,
        accept: (SongItem) -> Boolean = { true },
    ): List<SongItem> {
        if (seedSongId <= 0L || limit <= 0) return emptyList()
        val userId = api.currentUserId()
        val picked = LinkedHashMap<Long, SongItem>()
        return withContext(Dispatchers.IO) {
            runCatching { loadBatch(seedSongId, userId, limit, accept, picked) }
                .getOrElse { error ->
                    if (error is CancellationException) throw error
                    NPLogger.w(TAG, "批量获取心动模式推荐失败: songId=$seedSongId", error)
                }
            picked.values.toList()
        }
    }

    private suspend fun loadBatch(
        seedSongId: Long,
        userId: Long,
        limit: Int,
        accept: (SongItem) -> Boolean,
        picked: LinkedHashMap<Long, SongItem>,
    ) {
        val playlistId = likedPlaylistFor(userId) ?: return
        val pendingSeeds = arrayListOf(seedSongId)
        val seenSeeds = linkedSetOf(seedSongId)
        // 用 while 而不是 repeat：挂起函数里被 lambda 改写的局部变量会编译成 kotlin.jvm.internal.Ref，
        // 本包的域依赖白名单不允许引用它
        var rounds = 0
        while (rounds < MAX_BATCH_ROUNDS) {
            if (pendingSeeds.isEmpty()) return
            val seed = pendingSeeds.removeAt(pendingSeeds.lastIndex)
            rounds++
            val page = requestSongs(seed, playlistId, BATCH_PAGE_SIZE) ?: return
            // accept 会记录跳过次数，凑满后不能再检查页尾的候选
            for (song in page) {
                // 被过滤的歌曲也能作为请求起点，遇到重复页或空页时可回退到更早的起点
                if (seenSeeds.add(song.id)) pendingSeeds.add(song.id)
                if (song.id == seedSongId || song.id in picked || !accept(song)) continue
                picked[song.id] = song
                if (picked.size >= limit) return
            }
        }
        NPLogger.d(TAG, "心动模式批量取歌达到请求上限: picked=${picked.size}/$limit")
    }

    private suspend fun load(currentSongId: Long, userId: Long): SongItem? {
        val playlistId = likedPlaylistFor(userId) ?: return null
        val song = requestSongs(currentSongId, playlistId, count = 1)?.firstOrNull() ?: return null
        putCache(userId, currentSongId, song)
        return song
    }

    /** 未登录或没有红心歌单时返回 null，调用方静默降级。 */
    private suspend fun likedPlaylistFor(userId: Long): Long? {
        if (userId <= 0L) {
            // 未登录属于预期情况：静默降级，不打错误日志
            NPLogger.d(TAG, "心动模式跳过: 未登录")
            return null
        }
        val playlistId = resolveLikedPlaylistId(userId)
        if (playlistId == null || playlistId <= 0L) {
            // 没有真实红心歌单 id 时不能用 0 占位去请求，直接降级
            NPLogger.w(TAG, "心动模式跳过: 未找到红心歌单 userId=$userId")
            return null
        }
        return playlistId
    }

    /** 请求一页推荐；null 表示这次请求失败或不可用，空列表表示接口没给歌。 */
    private suspend fun requestSongs(currentSongId: Long, playlistId: Long, count: Int): List<SongItem>? {
        val raw = try {
            api.loadIntelligence(
                songId = currentSongId,
                playlistId = playlistId,
                startMusicId = currentSongId,
                count = count,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (io: IOException) {
            NPLogger.w(TAG, "心动模式请求失败: songId=$currentSongId", io)
            return null
        }
        return when (val result = PlaymodeIntelligenceResponseParser.parse(raw)) {
            is PlaymodeIntelligenceResult.Success -> result.songs
            PlaymodeIntelligenceResult.RequiresLogin -> {
                NPLogger.d(TAG, "心动模式不可用: 未登录 (code=301)")
                null
            }
            is PlaymodeIntelligenceResult.Failure -> {
                NPLogger.w(
                    TAG,
                    "心动模式失败: songId=$currentSongId code=${result.code} message=${result.message}"
                )
                // 诊断：2026-10-19 真机实测发现 data[] 元素是包装对象（歌曲字段在 songInfo 里），
                // 已由 PlaymodeIntelligenceResponseParser 兼容。这里再保留一次原始响应：
                // 若将来字段再次改名，日志能直接给出新形状，不需要重新抓包。
                // 只取前 800 字符，避免 logcat 单条上限截断关键信息。
                NPLogger.d(TAG, "心动模式原始响应(Failure): ${raw.take(800)}")
                null
            }
            // 空页不算失败，批量取歌仍可尝试其他起点
            // 不写成穷尽分支：编译器会补 NoWhenBranchMatchedException 兜底，
            // 域依赖白名单不允许本包引用 kotlin.NoWhenBranchMatchedException。
            else -> emptyList()
        }
    }

    private fun cachedSong(userId: Long, songId: Long): SongItem? {
        val key = CacheKey(userId = userId, songId = songId)
        synchronized(cacheLock) {
            val entry = cache[key] ?: return null
            if (nowMs() - entry.fetchedAtMs > CACHE_TTL_MS) {
                cache.remove(key)
                return null
            }
            return entry.song
        }
    }

    private fun putCache(userId: Long, songId: Long, song: SongItem) {
        synchronized(cacheLock) {
            cache[CacheKey(userId = userId, songId = songId)] = CacheEntry(song = song, fetchedAtMs = nowMs())
            while (cache.size > MAX_CACHE_ENTRIES) {
                val oldest = cache.keys.firstOrNull() ?: break
                cache.remove(oldest)
            }
        }
    }

    /**
     * 红心歌单 id 在同一个账号登录期间不会变，按 userId 记住它。
     *
     * 取它要先把「我创建和收藏的歌单」整页拉下来（生产实现是
     * `getUserPlaylists(limit = 1000)`），而心动模式每切一首歌都会走到这里。
     * 不缓存的话，每首歌都要重复两次「当前账号 + 红心歌单」请求，
     * 既慢又多打一次大响应。账号变了（userId 不同）自然命中不了，不会串号。
     */
    private suspend fun resolveLikedPlaylistId(userId: Long): Long? {
        synchronized(likedPlaylistLock) {
            if (likedPlaylistOwnerId == userId && likedPlaylistCachedId > 0L) {
                return likedPlaylistCachedId
            }
        }
        val resolved = api.likedPlaylistId(userId)
        if (resolved != null && resolved > 0L) {
            synchronized(likedPlaylistLock) {
                likedPlaylistOwnerId = userId
                likedPlaylistCachedId = resolved
            }
        }
        return resolved
    }
}

/**
 * 心动模式数据层的测试接缝。
 *
 * [NeteaseClient] 是 final class 且方法为阻塞调用，直接 mock 代价高，
 * 因此把仓库真正需要的四个动作抽成 interface，单测可用假实现替换。
 */
internal interface NeteasePlaymodeIntelligenceApi {

    /** 是否持有可用的登录态（MUSIC_U）。 */
    fun hasLogin(): Boolean

    /** 当前登录用户 id；未登录返回 0，不抛异常。 */
    fun currentUserId(): Long

    /** 「我喜欢的音乐」歌单 id；取不到返回 null。 */
    fun likedPlaylistId(userId: Long): Long?

    /** 调用 `/eapi/playmode/intelligence/list`（eapi 加密），返回原始 JSON。 */
    suspend fun loadIntelligence(songId: Long, playlistId: Long, startMusicId: Long, count: Int): String
}

/**
 * 生产实现：全部转发给 [NeteaseClient]。
 *
 * 这里刻意不缓存、不做业务判断，只负责把客户端返回的原始结构转成仓库需要的形状。
 */
internal class NeteaseClientPlaymodeIntelligenceApi(
    private val client: NeteaseClient,
) : NeteasePlaymodeIntelligenceApi {

    override fun hasLogin(): Boolean = client.hasLogin()

    override fun currentUserId(): Long {
        if (!client.hasLogin()) return 0L
        // 未登录 / 会话失效时客户端会抛异常，这里统一收敛成 0 交给上层静默降级
        return runCatching { client.getCurrentUserId() }.getOrDefault(0L)
    }

    override fun likedPlaylistId(userId: Long): Long? {
        if (userId <= 0L) return null
        val raw = runCatching { client.getLikedPlaylistId(userId) }.getOrNull() ?: return null
        return runCatching {
            val root = JSONObject(raw)
            if (root.optInt("code", -1) != 200) return null
            root.optLong("playlistId", 0L).takeIf { it > 0L }
        }.getOrNull()
    }

    override suspend fun loadIntelligence(
        songId: Long,
        playlistId: Long,
        startMusicId: Long,
        count: Int,
    ): String = client.getPlaymodeIntelligenceListCancellable(
        songId = songId,
        playlistId = playlistId,
        startMusicId = startMusicId,
        count = count,
    )
}
