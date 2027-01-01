package moe.ouom.neriplayer.platform.netease.playlist

import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteaseArtist
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
import moe.ouom.neriplayer.data.model.netease.cache.NETEASE_TRACK_CACHE_PREFIX
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.platform.netease.NeteasePlaylistCacheRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.isNeteaseRefusal
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseArtistSummaries
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongSubtitle
import moe.ouom.neriplayer.platform.netease.mapping.withCachedNeteaseSubtitle
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "NeteasePlaylistSourceFetcher"
private const val NETEASE_SOURCE_SONG_DETAIL_BATCH_SIZE = 300
internal const val NETEASE_SOURCE_SONG_DETAIL_PARALLELISM = 3
private const val NETEASE_RECENT_SIGNATURE_LIMIT = 100
private const val NETEASE_USER_PLAYLIST_PAGE_SIZE = 100
private const val NETEASE_USER_PLAYLIST_MAX_PAGES = 50
private const val UNRESOLVED_MARKER = "#unresolved@"
private const val PARTIAL_MARKER = "#partial"
internal const val NETEASE_UNRESOLVED_RETRY_MS = 6L * 60L * 60L * 1000L

internal interface NeteasePlaylistSourceGateway {
    fun hasLogin(): Boolean
    fun sourceWriter(): NeteaseSourceWriter? = null

    /** 把保存的登录信息交给客户端，后台刚启动时客户端里还没有 */
    fun syncCookiesAndHasLogin(): Boolean
    suspend fun getCurrentUserAccount(): String
    suspend fun getUserPlaylists(userId: Long, offset: Int, limit: Int): String
    suspend fun getPlaylistDetail(playlistId: Long): String
    suspend fun getSongDetail(ids: List<Long>): String
    fun readCache(playlistId: Long): CachedNeteasePlaylistDetail?
    fun saveCache(cache: CachedNeteasePlaylistDetail)
}

internal fun applyNeteaseCookiesAndHasLogin(
    client: NeteaseClient,
    cookies: Map<String, String>
): Boolean {
    client.setPersistedCookies(cookies)
    return cookies.hasNeteaseLogin()
}

private fun Map<String, String>.hasNeteaseLogin(): Boolean = !this["MUSIC_U"].isNullOrBlank()

private class ClientNeteasePlaylistSourceGateway(
    private val client: NeteaseClient,
    private val cookieRepo: NeteaseCookieRepository,
    private val cacheRepo: NeteasePlaylistCacheRepository?
) : NeteasePlaylistSourceGateway {
    override fun hasLogin(): Boolean = cookieRepo.getCookiesOnce().hasNeteaseLogin()
    override fun sourceWriter(): NeteaseSourceWriter = NeteaseSourceWriter(client, cookieRepo)

    override fun syncCookiesAndHasLogin(): Boolean = cookieRepo.withCurrentCookies { cookies ->
        applyNeteaseCookiesAndHasLogin(client, cookies)
    }

    override suspend fun getCurrentUserAccount(): String = client.getCurrentUserAccount()

    override suspend fun getUserPlaylists(userId: Long, offset: Int, limit: Int): String =
        client.getUserPlaylists(userId = userId, offset = offset, limit = limit)

    override suspend fun getPlaylistDetail(playlistId: Long): String =
        client.getPlaylistDetailCancellable(playlistId)

    override suspend fun getSongDetail(ids: List<Long>): String =
        client.getSongDetailCancellable(ids)

    override fun readCache(playlistId: Long): CachedNeteasePlaylistDetail? = cacheRepo?.read(playlistId)

    override fun saveCache(cache: CachedNeteasePlaylistDetail) {
        cacheRepo?.saveIfNewer(cache)
    }
}

class NeteasePlaylistSourceFetcher internal constructor(
    private val gateway: NeteasePlaylistSourceGateway,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    constructor(
        client: NeteaseClient,
        cookieRepo: NeteaseCookieRepository,
        cacheRepo: NeteasePlaylistCacheRepository? = null,
        clock: () -> Long = { System.currentTimeMillis() }
    ) : this(ClientNeteasePlaylistSourceGateway(client, cookieRepo, cacheRepo), clock)

    fun hasLogin(): Boolean = gateway.hasLogin()
    fun sourceWriter(): NeteaseSourceWriter? = gateway.sourceWriter()

    suspend fun fetchPlaylist(
        playlistId: Long,
        previousSignature: String? = null,
        forceRefresh: Boolean = false
    ): PlaylistSourceFetchResult = withContext(Dispatchers.IO) {
        val startedAtMs = clock()
        readPlaylist(playlistId) { parsed -> resolvePlaylist(playlistId, parsed, startedAtMs, previousSignature, forceRefresh) }
    }

    /** 真要删歌之前再核对一次：歌单里现在有哪些歌，只用来认身份 */
    suspend fun listMembers(playlistId: Long): PlaylistSourceFetchResult = withContext(Dispatchers.IO) {
        readPlaylist(playlistId) { parsed ->
            PlaylistSourceFetchResult.Updated(
                songs = emptyList(),
                snapshotSignature = "",
                unavailableSongs = (parsed.orderedIds + parsed.unlistedIds).map(::neteasePlaceholderSong),
                complete = parsed.addsUp
            )
        }
    }

    private suspend fun readPlaylist(
        playlistId: Long,
        use: suspend (ParsedNeteasePlaylist) -> PlaylistSourceFetchResult
    ): PlaylistSourceFetchResult {
        gateway.syncCookiesAndHasLogin()
        return runCatchingNonCancellation {
            val root = JSONObject(gateway.getPlaylistDetail(playlistId)).requireNeteaseSuccess()
            val parsed = parseNeteasePlaylistDetail(root, playlistId)
            if (parsed.saysAnything) use(parsed) else parsed.incomplete()
        }.getOrElse { error ->
            NPLogger.w(TAG, "Read NetEase playlist failed: playlistId=$playlistId", error)
            classifyNeteaseException(error)
        }
    }

    private suspend fun resolvePlaylist(
        playlistId: Long,
        parsed: ParsedNeteasePlaylist,
        startedAtMs: Long,
        previousSignature: String?,
        forceRefresh: Boolean
    ): PlaylistSourceFetchResult {
        val signature = parsed.signature
        if (!forceRefresh && previousSignature != null && previousSignature.stillCovers(signature, startedAtMs)) {
            return PlaylistSourceFetchResult.Unchanged(
                snapshotSignature = previousSignature,
                displayName = parsed.nonBlankName,
                coverUrl = parsed.nonBlankCoverUrl,
                complete = parsed.addsUp
            )
        }
        val tracks = resolveTracks(parsed, gateway.readCache(playlistId))
        updateCacheIfComplete(playlistId, parsed, tracks, startedAtMs)
        return PlaylistSourceFetchResult.Updated(
            songs = tracks.songs,
            snapshotSignature = signature + tracks.retryMarker(startedAtMs),
            displayName = parsed.nonBlankName,
            coverUrl = parsed.nonBlankCoverUrl,
            unavailableSongs = (tracks.missingIds + parsed.unlistedIds).map(::neteasePlaceholderSong),
            complete = parsed.addsUp && !tracks.lookupFailed,
            shortfall = tracks.failure
        )
    }

    private fun updateCacheIfComplete(
        playlistId: Long,
        parsed: ParsedNeteasePlaylist,
        tracks: ResolvedNeteaseTracks,
        startedAtMs: Long
    ) {
        // 可以同步已拿到的歌曲，但不能把缺歌或用旧数据补齐的结果写成新版缓存。
        if (tracks.missingIds.isNotEmpty()) {
            NPLogger.w(TAG, "NetEase song details missing: playlistId=$playlistId, resolved=${tracks.songs.size}/${parsed.orderedIds.size}")
        } else if (parsed.addsUp && !tracks.usedLegacyFallback) {
            gateway.saveCache(buildNeteaseCache(playlistId, parsed, parsed.orderedIds, tracks.songs, startedAtMs))
        }
    }

    suspend fun loadUserPlaylistCandidates(): List<PlaylistSyncSourceCandidate> =
        withContext(Dispatchers.IO) {
            if (!gateway.syncCookiesAndHasLogin()) return@withContext emptyList()
            try {
                collectUserPlaylistCandidates(parseNeteaseAccountUserId(gateway.getCurrentUserAccount()))
            } catch (error: NeteaseApiException) {
                if (classifyNeteaseApiCode(error.code) != PlaylistSyncSourceStatus.AUTH_REQUIRED) throw error
                throw PlaylistSourceAuthRequiredException(error)
            }
        }

    private suspend fun collectUserPlaylistCandidates(userId: Long): List<PlaylistSyncSourceCandidate> {
        val collected = LinkedHashMap<Long, PlaylistSyncSourceCandidate>()
        var offset = 0
        for (pageIndex in 0 until NETEASE_USER_PLAYLIST_MAX_PAGES) {
            // 请求本身不会随取消中断，面板关掉后至少不再读下一页
            currentCoroutineContext().ensureActive()
            val raw = gateway.getUserPlaylists(userId, offset, NETEASE_USER_PLAYLIST_PAGE_SIZE)
            val page = parseNeteaseUserPlaylistCandidatesPage(raw)
            page.candidates.forEach { collected.putIfAbsent(it.remoteId, it) }
            if (!page.canContinue()) break
            offset += page.rawCount
        }
        return collected.values.toList()
    }

    private suspend fun resolveTracks(
        parsed: ParsedNeteasePlaylist,
        cache: CachedNeteasePlaylistDetail?
    ): ResolvedNeteaseTracks {
        val legacy = cache != null && !cache.recentTrackSignature.startsWith(NETEASE_TRACK_CACHE_PREFIX)
        val cachedTracks = cache?.tracks.orEmpty()
        val known = LinkedHashMap<Long, SongItem>()
        if (!legacy) cachedTracks.associateTo(known) { it.id to it.toCanonicalSongItem() }
        known.mergeTrackDetails(parsed.tracks)
        val lookup = NeteaseSongLookup(gateway)
        val requested = parsed.orderedIds.filterNot { it in known }
        val failure = lookup.askFor(requested)
        known.mergeTrackDetails(lookup.received)
        val usedLegacyFallback = legacy && restoreMissingTracks(cachedTracks, requested, known)
        return ResolvedNeteaseTracks(parsed.orderedIds, known, lookup.everyBatchAnswered, failure, usedLegacyFallback)
    }

    private fun MutableMap<Long, SongItem>.mergeTrackDetails(tracks: List<SongItem>) {
        for (track in tracks) {
            val known = this[track.id]
            this[track.id] = if (known == null) track else track.filledFrom(known)
        }
    }

    /** 旧缓存缺少副标题，只补回本次仍在歌单里且详情接口没返回的歌。 */
    private fun restoreMissingTracks(
        cachedTracks: List<CachedNeteasePlaylistTrack>,
        requested: List<Long>,
        known: MutableMap<Long, SongItem>
    ): Boolean {
        val missing = requested.filterNotTo(hashSetOf()) { it in known }
        if (missing.isEmpty()) return false
        val before = known.size
        for (track in cachedTracks) {
            if (track.id in missing) known[track.id] = track.toCanonicalSongItem()
        }
        return known.size > before
    }
}

/** 分批查歌曲详情，中途被拒绝时已经拿到的都留着 */
private class NeteaseSongLookup(private val gateway: NeteasePlaylistSourceGateway) {
    val received = ArrayList<SongItem>()
    var everyBatchAnswered = true
        private set
    private val receiving = Mutex()

    /**
     * 返回没查完的原因
     *
     * 几批一组，拿完一组才开始下一组：有一批被拒绝时后面的组还没开始，不会趁着逐个取消的空当又发出去
     */
    suspend fun askFor(ids: List<Long>): PlaylistSourceFetchResult.Failed? = runCatchingNonCancellation {
        ids.chunked(NETEASE_SOURCE_SONG_DETAIL_BATCH_SIZE).chunked(NETEASE_SOURCE_SONG_DETAIL_PARALLELISM).forEach { group ->
            coroutineScope { group.map { batch -> async { askForBatch(batch) } }.awaitAll() }
        }
    }.exceptionOrNull()?.let { error ->
        NPLogger.w(TAG, "NetEase song details stopped: received=${received.size}/${ids.size}", error)
        classifyNeteaseException(error)
    }

    /** 读完就地解析，整段回答不用留到最后；被拒绝时马上抛出，剩下的批次不再发 */
    private suspend fun askForBatch(ids: List<Long>) {
        val root = JSONObject(gateway.getSongDetail(ids)).requireNeteaseSuccess()
        val songs = root.optJSONArray("songs")
        val parsed = parseNeteaseTracksArray(songs)
        receiving.withLock {
            received += parsed
            if (songs == null) everyBatchAnswered = false
        }
    }
}

private class ResolvedNeteaseTracks(
    orderedIds: List<Long>,
    songsById: Map<Long, SongItem>,
    private val everyBatchAnswered: Boolean,
    val failure: PlaylistSourceFetchResult.Failed?,
    val usedLegacyFallback: Boolean
) {
    val songs: List<SongItem> = orderedIds.mapNotNull { songsById[it] }
    val missingIds: List<Long> = orderedIds.filterNot { it in songsById }

    /** 没查完，有一批没给歌曲列表，或一首详情都没拿到，多半是接口出错 */
    val lookupFailed: Boolean
        get() = failure != null || !everyBatchAnswered || missingIds.isNotEmpty() && songs.isEmpty()

    /** 有歌没拿到详情时带上试过的时间，过一阵再试；接口出错的下次同步就再试 */
    fun retryMarker(triedAtMs: Long): String = when {
        lookupFailed -> "${UNRESOLVED_MARKER}0"
        missingIds.isEmpty() && !usedLegacyFallback -> ""
        else -> "$UNRESOLVED_MARKER$triedAtMs"
    }
}

/**
 * [orderedIds] 是列出来的歌，[unlistedIds] 是没列出却给了详情的，说不清还在不在歌单里：不加，也不移除
 *
 * [addsUp] 是原样的回答说得通，说不通的只能拿来加歌，不能拿来断定少了哪些
 */
private data class ParsedNeteasePlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val playCount: Long,
    val trackCount: Int,
    val tracks: List<SongItem>,
    val orderedIds: List<Long>,
    val unlistedIds: List<Long>,
    val saysAnything: Boolean,
    val addsUp: Boolean
) {
    /** 说不通的另作标记，等平台给出说得通的同一份时才不会当成没有变化 */
    val signature: String
        get() = computeNeteaseTrackIdsSignature(trackCount, orderedIds, unlistedIds) + if (addsUp) "" else PARTIAL_MARKER

    /** 不是这个歌单，或者一首没列又不是明说没有，连能加哪些歌都说不清 */
    fun incomplete(): PlaylistSourceFetchResult.Failed {
        val reason = "got=$id, trackIds=${orderedIds.size}/$trackCount"
        NPLogger.w(TAG, "NetEase playlist detail incomplete: $reason")
        return PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE, reason)
    }

    val nonBlankName: String?
        get() = name.takeIf { it.isNotBlank() }

    val nonBlankCoverUrl: String?
        get() = coverUrl.takeIf { it.isNotBlank() }
}

/** 曲目没变就算没变化；有歌没拿到详情时，隔一段时间再试一次 */
private fun String.stillCovers(signature: String, nowMs: Long): Boolean {
    if (this == signature) return true
    val triedAtMs = markedAtMs(signature) ?: return false
    return nowMs - triedAtMs in 0L until NETEASE_UNRESOLVED_RETRY_MS
}

/** 同一份曲目上次留下的时间，曲目变了或没留时间时是 null */
private fun String.markedAtMs(signature: String): Long? =
    removePrefix("$signature$UNRESOLVED_MARKER").toLongOrNull()

/** 只用来认身份，内容不会写进歌单 */
private fun neteasePlaceholderSong(id: Long): SongItem = SongItem(
    id = id,
    name = "",
    artist = "",
    album = SongSourceTags.NETEASE,
    albumId = 0L,
    durationMs = 0L,
    coverUrl = null,
    channelId = "netease",
    audioId = id.toString()
)

private fun parseNeteasePlaylistDetail(root: JSONObject, playlistId: Long): ParsedNeteasePlaylist {
    val pl = root.optJSONObject("playlist") ?: throw NeteaseApiException(root.optInt("code"), "playlist missing")
    val id = pl.optLong("id", 0L)
    val listed = pl.optJSONArray("trackIds").entryIds().filter { it > 0L }.distinct()
    val shown = pl.optJSONArray("tracks").entryIds().filter { it > 0L }.distinct()
    val orderedIds = listed.ifEmpty { shown }
    val addsUp = pl.addsUp(playlistId)
    return ParsedNeteasePlaylist(
        id = id,
        name = pl.optString("name", ""),
        coverUrl = pl.optString("coverImgUrl", "").replaceFirst("http://", "https://"),
        playCount = pl.optLong("playCount", 0L),
        trackCount = pl.optInt("trackCount", -1),
        tracks = parseNeteaseTracksArray(pl.optJSONArray("tracks")),
        orderedIds = orderedIds,
        unlistedIds = shown - orderedIds.toSet(),
        saysAnything = addsUp || (orderedIds.isNotEmpty() && (id == playlistId || id <= 0L)),
        addsUp = addsUp
    )
}

/**
 * 原样的回答说不说得通：写明是这个歌单，编号列表和总数一首不差，给了详情的歌也都在编号列表里，
 * 每一条都读得懂、没有重复
 */
private fun JSONObject.addsUp(playlistId: Long): Boolean {
    val listed = (optJSONArray("trackIds") ?: return false).entryIds()
    val shown = optJSONArray("tracks").entryIds()
    return optLong("id") == playlistId && optInt("trackCount", -1) == listed.size &&
        listed.namesEachOnce() && shown.namesEachOnce() && listed.toHashSet().containsAll(shown)
}

private fun List<Long>.namesEachOnce(): Boolean = none { it <= 0L } && distinct().size == size

/** 缺少 code 字段也不算成功 */
private fun JSONObject.requireNeteaseSuccess(): JSONObject {
    if (optInt("code", -1) == 200) return this
    throw neteaseApiFailureOrNull(this) ?: NeteaseApiException(-1, "code missing")
}

private fun classifyNeteaseApiCode(code: Int): PlaylistSyncSourceStatus = when (code) {
    301, 401 -> PlaylistSyncSourceStatus.AUTH_REQUIRED
    404, 200 -> PlaylistSyncSourceStatus.NOT_FOUND
    else -> PlaylistSyncSourceStatus.FAILED
}

private fun classifyNeteaseException(error: Throwable): PlaylistSourceFetchResult.Failed {
    val status = when (error) {
        is NeteaseApiException -> classifyNeteaseApiCode(error.code)
        // 平台答了话只是不肯给，马上再拉也是一样；没连上的才值得过一会儿再试
        is IOException -> when {
            error.message.orEmpty().startsWith("HTTP 4") -> PlaylistSyncSourceStatus.FAILED
            else -> PlaylistSyncSourceStatus.NETWORK_ERROR
        }
        else -> PlaylistSyncSourceStatus.FAILED
    }
    return PlaylistSourceFetchResult.Failed(status = status, message = error.message, refused = error.isNeteaseRefusal())
}

private fun parseNeteaseTracksArray(tracks: JSONArray?): List<SongItem> {
    if (tracks == null) return emptyList()
    val list = ArrayList<SongItem>(tracks.length())
    for (i in 0 until tracks.length()) {
        val obj = tracks.optJSONObject(i) ?: continue
        parseCanonicalNeteaseSong(obj)?.let(list::add)
    }
    return list
}

/** 读不懂的条目也占一个位置，记成 0 */
private fun JSONArray?.entryIds(): List<Long> =
    if (this == null) emptyList() else List(length()) { optJSONObject(it)?.optLong("id", 0L)?.coerceAtLeast(0L) ?: 0L }

private fun httpsUrlOrNull(raw: String): String? = raw
    .trim()
    .replaceFirst("http://", "https://")
    .takeIf { it.isNotEmpty() }

/** 有的回答只给一部分，没给的沿用已经存下的，给了的以新的为准 */
private fun SongItem.filledFrom(known: SongItem): SongItem {
    val artistsFrom = if (artist.isBlank()) known else this
    return withCachedNeteaseSubtitle(known.subtitle).copy(
        artist = artistsFrom.artist,
        neteaseArtists = artistsFrom.neteaseArtists,
        durationMs = if (durationMs > 0L) durationMs else known.durationMs
    ).withAlbumFrom(known)
}

/** 换了专辑时旧封面不再适用，只有没说换才补 */
private fun SongItem.withAlbumFrom(known: SongItem): SongItem {
    if (namesOtherAlbumThan(known)) return this
    val cover = coverUrl ?: known.coverUrl
    return copy(
        album = if (hasAlbumName()) album else known.album,
        albumId = known.albumId,
        coverUrl = cover,
        originalCoverUrl = cover
    )
}

private fun SongItem.hasAlbumName(): Boolean = album != SongSourceTags.NETEASE

private fun SongItem.namesOtherAlbumThan(known: SongItem): Boolean = albumId != known.albumId && (albumId != 0L || hasAlbumName())

private fun resolveNeteaseAlbumObject(track: JSONObject): JSONObject =
    track.optJSONObject("al") ?: track.optJSONObject("album") ?: JSONObject()

private fun parseCanonicalNeteaseSong(t: JSONObject): SongItem? {
    val id = t.optLong("id", 0L)
    val name = t.optString("name", "")
    if (id == 0L || name.isBlank()) return null
    val artistItems = parseNeteaseArtistSummaries(t.optJSONArray("ar"))
    val al = resolveNeteaseAlbumObject(t)
    val cover = httpsUrlOrNull(al.optString("picUrl", ""))
    return SongItem(
        id = id,
        name = name,
        artist = artistItems.joinToString(" / ") { it.name },
        album = "${SongSourceTags.NETEASE}${al.optString("name", "")}",
        albumId = al.optLong("id", 0L),
        durationMs = t.optLong("dt", 0L),
        coverUrl = cover,
        originalCoverUrl = cover,
        channelId = "netease",
        audioId = id.toString(),
        neteaseArtists = artistItems,
        subtitle = parseNeteaseSongSubtitle(t)
    )
}

/** 登录失效时平台照样回成功，只是没有账号资料 */
private fun parseNeteaseAccountUserId(raw: String): Long {
    val root = JSONObject(raw)
    val code = root.optInt("code", -1)
    if (code != 200) throw NeteaseApiException(code, root.optString("message"))
    return root.optJSONObject("profile")?.optLong("userId")?.takeIf { it > 0L }
        ?: throw PlaylistSourceAuthRequiredException()
}

internal data class ParsedNeteaseCandidatesPage(
    val candidates: List<PlaylistSyncSourceCandidate>,
    val rawCount: Int,
    val hasMore: Boolean
) {
    fun canContinue(): Boolean = hasMore && rawCount > 0
}

private fun parseNeteaseUserPlaylistCandidate(item: JSONObject): PlaylistSyncSourceCandidate? {
    val id = item.optLong("id", 0L)
    val name = item.optString("name", "")
    if (id <= 0L || name.isBlank()) return null
    val creator = item.optJSONObject("creator")?.optString("nickname", "").orEmpty()
    return PlaylistSyncSourceCandidate(
        sourceType = PlaylistSyncSourceType.NETEASE_PLAYLIST,
        remoteId = id,
        displayName = name,
        coverUrl = httpsUrlOrNull(item.optString("coverImgUrl", "")),
        trackCount = item.optInt("trackCount", 0),
        subtitle = creator
    )
}

internal fun parseNeteaseUserPlaylistCandidatesPage(raw: String): ParsedNeteaseCandidatesPage {
    val root = JSONObject(raw)
    val code = root.optInt("code", -1)
    if (code != 200) throw NeteaseApiException(code, root.optString("message"))
    val array = root.optJSONArray("playlist") ?: throw NeteaseApiException(code, "playlist list missing")
    val list = ArrayList<PlaylistSyncSourceCandidate>(array.length())
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        parseNeteaseUserPlaylistCandidate(item)?.let(list::add)
    }
    return ParsedNeteaseCandidatesPage(
        candidates = list,
        rawCount = array.length(),
        hasMore = root.optBoolean("more", false)
    )
}

/** 只在详情里出现的编号另起一段，变成正式列出时签名也会变 */
internal fun computeNeteaseTrackIdsSignature(
    expectedTrackCount: Int,
    trackIds: List<Long>,
    unlistedIds: List<Long> = emptyList()
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val payload = buildString((trackIds.size + unlistedIds.size) * 10) {
        append(expectedTrackCount)
        append('#')
        trackIds.forEach { id ->
            append(id)
            append(',')
        }
        unlistedIds.forEach { id ->
            append('|')
            append(id)
        }
    }
    val hash = digest.digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    // 曲目没变的旧绑定也要重新拉取一次，才能给本地已有歌曲补全副标题。
    return "$NETEASE_TRACK_CACHE_PREFIX$expectedTrackCount:${trackIds.size}:$hash"
}

private fun buildNeteaseCache(
    playlistId: Long,
    parsed: ParsedNeteasePlaylist,
    orderedIds: List<Long>,
    tracks: List<SongItem>,
    savedAtMs: Long
): CachedNeteasePlaylistDetail {
    val recentSig = buildString {
        append(NETEASE_TRACK_CACHE_PREFIX)
        append(parsed.trackCount)
        append('#')
        orderedIds.take(NETEASE_RECENT_SIGNATURE_LIMIT).forEachIndexed { index, id ->
            append(index)
            append(':')
            append(id)
            append('|')
        }
    }
    return CachedNeteasePlaylistDetail(
        playlistId = playlistId,
        header = CachedNeteasePlaylistHeader(
            id = playlistId,
            name = parsed.name,
            coverUrl = parsed.coverUrl,
            playCount = parsed.playCount,
            trackCount = parsed.trackCount
        ),
        recentTrackSignature = recentSig,
        tracks = tracks.map { song ->
            CachedNeteasePlaylistTrack(
                id = song.id,
                name = song.name,
                subtitle = song.subtitle,
                artist = song.artist,
                album = song.album,
                albumId = song.albumId,
                durationMs = song.durationMs,
                coverUrl = song.coverUrl,
                audioId = song.audioId,
                artists = song.neteaseArtists.orEmpty().map {
                    CachedNeteaseArtist(id = it.id, name = it.name)
                },
                addedAt = song.addedAt
            )
        },
        savedAtMs = savedAtMs
    )
}

private fun CachedNeteasePlaylistTrack.toCanonicalSongItem(): SongItem = SongItem(
    id = id,
    name = name,
    subtitle = subtitle,
    artist = artist,
    album = album,
    albumId = albumId,
    durationMs = durationMs,
    coverUrl = coverUrl,
    originalCoverUrl = coverUrl,
    channelId = "netease",
    audioId = audioId ?: id.toString(),
    neteaseArtists = artists.map { NeteaseArtistSummary(id = it.id, name = it.name) },
    addedAt = addedAt
)
