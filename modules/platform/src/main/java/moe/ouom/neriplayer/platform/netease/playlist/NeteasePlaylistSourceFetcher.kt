package moe.ouom.neriplayer.platform.netease.playlist

import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteaseArtist
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.platform.netease.NeteasePlaylistCacheRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseArtistSummaries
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
internal const val NETEASE_UNRESOLVED_RETRY_MS = 6L * 60L * 60L * 1000L

internal interface NeteasePlaylistSourceGateway {
    fun hasLogin(): Boolean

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
        cacheRepo: NeteasePlaylistCacheRepository? = null
    ) : this(ClientNeteasePlaylistSourceGateway(client, cookieRepo, cacheRepo))

    fun hasLogin(): Boolean = gateway.hasLogin()

    suspend fun fetchPlaylist(
        playlistId: Long,
        previousSignature: String? = null,
        forceRefresh: Boolean = false
    ): PlaylistSourceFetchResult = withContext(Dispatchers.IO) {
        gateway.syncCookiesAndHasLogin()
        try {
            fetchPlaylistAttempt(playlistId, previousSignature, forceRefresh)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "Fetch NetEase playlist failed: playlistId=$playlistId", error)
            classifyNeteaseException(error)
        }
    }

    private suspend fun fetchPlaylistAttempt(
        playlistId: Long,
        previousSignature: String?,
        forceRefresh: Boolean
    ): PlaylistSourceFetchResult {
        val startedAtMs = clock()
        val root = JSONObject(gateway.getPlaylistDetail(playlistId))
        val parsed = parseNeteasePlaylistDetail(root)
            ?: return parseNeteasePlaylistFailure(root)
        val orderedIds = extractCompleteTrackIdsOrNull(playlistId, parsed)
            ?: return PlaylistSourceFetchResult.Failed(
                status = PlaylistSyncSourceStatus.INCOMPLETE,
                message = "incompleteTrackIds=${parsed.orderedIds.size}/${parsed.trackCount}"
            )
        val signature = computeNeteaseTrackIdsSignature(parsed.trackCount, orderedIds + parsed.unlistedIds)
        if (!forceRefresh && previousSignature != null && previousSignature.stillCovers(signature, startedAtMs)) {
            return PlaylistSourceFetchResult.Unchanged(
                snapshotSignature = previousSignature,
                displayName = parsed.nonBlankName,
                coverUrl = parsed.nonBlankCoverUrl,
                complete = previousSignature == signature || !parsed.countContradicted
            )
        }
        val contradictedSinceMs = parsed.openContradictionSince(previousSignature, signature, startedAtMs)
        return resolveAndCommitPlaylist(playlistId, parsed, orderedIds, signature, startedAtMs, contradictedSinceMs)
    }

    private suspend fun resolveAndCommitPlaylist(
        playlistId: Long,
        parsed: ParsedNeteasePlaylist,
        orderedIds: List<Long>,
        signature: String,
        startedAtMs: Long,
        contradictedSinceMs: Long?
    ): PlaylistSourceFetchResult {
        val tracks = resolveTracks(parsed, orderedIds, readCachedSongsById(playlistId))
        val complete = contradictedSinceMs == null && !tracks.lookupFailed
        // 下架的歌平台一直不给详情，不能让它们挡住整个歌单
        if (tracks.missingIds.isNotEmpty()) {
            NPLogger.w(TAG, "NetEase song details missing: playlistId=$playlistId, resolved=${tracks.songs.size}/${orderedIds.size}")
        } else if (!parsed.countContradicted) {
            gateway.saveCache(buildNeteaseCache(playlistId, parsed, orderedIds, tracks.songs, startedAtMs))
        }
        return PlaylistSourceFetchResult.Updated(
            songs = tracks.songs,
            snapshotSignature = signature + tracks.retryMarker(startedAtMs, contradictedSinceMs),
            displayName = parsed.nonBlankName,
            coverUrl = parsed.nonBlankCoverUrl,
            unavailableSongs = (tracks.missingIds + parsed.unlistedIds).map(::neteasePlaceholderSong),
            complete = complete
        )
    }

    private fun readCachedSongsById(playlistId: Long): Map<Long, SongItem> =
        gateway.readCache(playlistId)?.tracks.orEmpty().associate { it.id to it.toCanonicalSongItem() }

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
        orderedIds: List<Long>,
        cachedById: Map<Long, SongItem>
    ): ResolvedNeteaseTracks {
        val known = LinkedHashMap(cachedById)
        parsed.tracks.associateByTo(known) { it.id }
        val batches = fetchMissingSongDetails(orderedIds.filterNot { it in known })
        batches.filterNotNull().flatten().associateByTo(known) { it.id }
        return ResolvedNeteaseTracks(orderedIds, known, everyBatchAnswered = null !in batches)
    }

    /** 几批一组，拿完一组才开始下一组：有一批被拒绝时后面的组还没开始，不会趁着逐个取消的空当又发出去 */
    private suspend fun fetchMissingSongDetails(missingIds: List<Long>): List<List<SongItem>?> =
        missingIds.chunked(NETEASE_SOURCE_SONG_DETAIL_BATCH_SIZE)
            .chunked(NETEASE_SOURCE_SONG_DETAIL_PARALLELISM)
            .flatMap { group ->
                coroutineScope { group.map { ids -> async { fetchSongDetailBatch(ids) } }.awaitAll() }
            }

    /** 读完就地解析，整段回答不用留到最后；被拒绝时马上抛出，剩下的批次不再发。没给歌曲列表时是 null */
    private suspend fun fetchSongDetailBatch(ids: List<Long>): List<SongItem>? {
        val root = JSONObject(gateway.getSongDetail(ids))
        val code = root.optInt("code", -1)
        if (code != 200) throw NeteaseApiException(code, root.optString("message", "code $code"))
        return root.optJSONArray("songs")?.let { parseNeteaseTracksArray(it) }
    }
}

private class ResolvedNeteaseTracks(
    orderedIds: List<Long>,
    songsById: Map<Long, SongItem>,
    private val everyBatchAnswered: Boolean
) {
    val songs: List<SongItem> = orderedIds.mapNotNull { songsById[it] }
    val missingIds: List<Long> = orderedIds.filterNot { it in songsById }

    /** 有一批没给歌曲列表，或一首详情都没拿到，多半是接口出错 */
    val lookupFailed: Boolean
        get() = missingIds.isNotEmpty() && (songs.isEmpty() || !everyBatchAnswered)

    /** 有歌没拿到详情时带上试过的时间，总数对不上时带上最早看到的时间，过一阵再试；接口出错的下次同步就再试 */
    fun retryMarker(triedAtMs: Long, contradictedSinceMs: Long?): String = when {
        lookupFailed -> "${UNRESOLVED_MARKER}0"
        contradictedSinceMs != null -> "$UNRESOLVED_MARKER$contradictedSinceMs"
        missingIds.isEmpty() -> ""
        else -> "$UNRESOLVED_MARKER$triedAtMs"
    }
}

private data class ParsedNeteasePlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val playCount: Long,
    val trackCount: Int,
    val tracks: List<SongItem>,
    val trackIds: List<Long>,
    val listedAsEmpty: Boolean
) {
    val orderedIds: List<Long> = trackIds.ifEmpty { tracks.map { it.id } }.distinct()

    /** 编号列表里没有、却给了详情的歌，说不清还在不在歌单里：不加，也不移除 */
    val unlistedIds: List<Long> = tracks.map { it.id }.distinct() - orderedIds.toSet()

    /** 列出的歌比说好的总数还多，列出的可以加，没列出的不能当成已移出 */
    val countContradicted: Boolean
        get() = trackCount < orderedIds.size + unlistedIds.size

    /**
     * 总数对不上的回答最早是什么时候看到的，对得上时是 null
     *
     * 过一阵再看还是同一份回答，说明平台对这个歌单就是这么算的，不能让移出的歌从此都删不掉，也给 null
     */
    fun openContradictionSince(previousSignature: String?, signature: String, nowMs: Long): Long? {
        if (!countContradicted || previousSignature == signature) return null
        val sinceMs = previousSignature?.markedAtMs(signature)?.takeIf { it in 1L..nowMs } ?: return nowMs
        return sinceMs.takeIf { nowMs - it < NETEASE_UNRESOLVED_RETRY_MS }
    }

    val nonBlankName: String?
        get() = name.takeIf { it.isNotBlank() }

    val nonBlankCoverUrl: String?
        get() = coverUrl.takeIf { it.isNotBlank() }
}

private fun extractCompleteTrackIdsOrNull(
    playlistId: Long,
    parsed: ParsedNeteasePlaylist
): List<Long>? {
    val orderedIds = parsed.orderedIds
    // 不是这个歌单、没说有多少首、给少了、或一首没列又不是明说没有，都不能拿来判断哪些歌已被移出
    val listed = orderedIds.isNotEmpty() || parsed.listedAsEmpty
    if (parsed.id != playlistId || parsed.trackCount < 0 || orderedIds.size < parsed.trackCount || !listed) {
        NPLogger.w(
            TAG,
            "NetEase playlist detail incomplete: playlistId=$playlistId, got=${parsed.id}, ids=${orderedIds.size}, trackCount=${parsed.trackCount}"
        )
        return null
    }
    return orderedIds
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

private fun parseNeteasePlaylistDetail(root: JSONObject): ParsedNeteasePlaylist? {
    if (root.optInt("code", -1) != 200) return null
    val pl = root.optJSONObject("playlist") ?: return null
    return ParsedNeteasePlaylist(
        id = pl.optLong("id", 0L),
        name = pl.optString("name", ""),
        coverUrl = pl.optString("coverImgUrl", "").replaceFirst("http://", "https://"),
        playCount = pl.optLong("playCount", 0L),
        trackCount = pl.optInt("trackCount", -1),
        tracks = parseNeteaseTracksArray(pl.optJSONArray("tracks")),
        trackIds = parseNeteaseTrackIdsArray(pl.optJSONArray("trackIds")),
        listedAsEmpty = listsNoTracks(pl)
    )
}

/** 清空的歌单会明确给出空列表；列表缺失、类型不对或里面的条目读不懂，都可能是残缺的响应 */
private fun listsNoTracks(playlist: JSONObject): Boolean =
    setOfNotNull(playlist.entryCount("trackIds"), playlist.entryCount("tracks")) == setOf(0)

/** 没有这一项时是 null，有却不是列表时是 -1 */
private fun JSONObject.entryCount(name: String): Int? =
    if (isNull(name)) null else optJSONArray(name)?.length() ?: -1

private fun classifyNeteaseApiCode(code: Int): PlaylistSyncSourceStatus = when (code) {
    301, 401 -> PlaylistSyncSourceStatus.AUTH_REQUIRED
    404, 200 -> PlaylistSyncSourceStatus.NOT_FOUND
    else -> PlaylistSyncSourceStatus.FAILED
}

private fun parseNeteasePlaylistFailure(root: JSONObject): PlaylistSourceFetchResult.Failed {
    val code = root.optInt("code", -1)
    val message = root.optString("message", "").ifBlank { "code $code" }
    return PlaylistSourceFetchResult.Failed(status = classifyNeteaseApiCode(code), message = message)
}

private fun classifyNeteaseException(error: Exception): PlaylistSourceFetchResult.Failed {
    val status = when (error) {
        is NeteaseApiException -> classifyNeteaseApiCode(error.code)
        // 平台答了话只是不肯给，马上再拉也是一样；没连上的才值得过一会儿再试
        is IOException -> when {
            error.message.orEmpty().startsWith("HTTP 4") -> PlaylistSyncSourceStatus.FAILED
            else -> PlaylistSyncSourceStatus.NETWORK_ERROR
        }
        else -> PlaylistSyncSourceStatus.FAILED
    }
    return PlaylistSourceFetchResult.Failed(status = status, message = error.message)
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

private fun parseNeteaseTrackIdsArray(trackIds: JSONArray?): List<Long> {
    if (trackIds == null) return emptyList()
    val ids = ArrayList<Long>(trackIds.length())
    for (i in 0 until trackIds.length()) {
        val id = trackIds.optJSONObject(i)?.optLong("id", 0L) ?: 0L
        if (id > 0L) ids.add(id)
    }
    return ids
}

private fun httpsUrlOrNull(raw: String): String? = raw
    .trim()
    .replaceFirst("http://", "https://")
    .takeIf { it.isNotEmpty() }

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
        neteaseArtists = artistItems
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

internal fun computeNeteaseTrackIdsSignature(expectedTrackCount: Int, trackIds: List<Long>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val payload = buildString(trackIds.size * 10) {
        append(expectedTrackCount)
        append('#')
        trackIds.forEach { id ->
            append(id)
            append(',')
        }
    }
    val hash = digest.digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return "$expectedTrackCount:${trackIds.size}:$hash"
}

private fun buildNeteaseCache(
    playlistId: Long,
    parsed: ParsedNeteasePlaylist,
    orderedIds: List<Long>,
    tracks: List<SongItem>,
    savedAtMs: Long
): CachedNeteasePlaylistDetail {
    val recentSig = buildString {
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
