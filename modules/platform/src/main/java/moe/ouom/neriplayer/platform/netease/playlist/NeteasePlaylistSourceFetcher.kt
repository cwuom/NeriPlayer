package moe.ouom.neriplayer.platform.netease.playlist

import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteaseArtist
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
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
private const val NETEASE_RECENT_SIGNATURE_LIMIT = 100
private const val NETEASE_USER_PLAYLIST_PAGE_SIZE = 100
private const val NETEASE_USER_PLAYLIST_MAX_PAGES = 50

internal interface NeteasePlaylistSourceGateway {
    fun syncCookiesAndHasLogin(): Boolean
    suspend fun getCurrentUserId(): Long
    suspend fun getUserPlaylists(userId: Long, offset: Int, limit: Int): String
    suspend fun getPlaylistDetail(playlistId: Long): String
    suspend fun getSongDetail(ids: List<Long>): String
    fun readCache(playlistId: Long): CachedNeteasePlaylistDetail?
    fun saveCache(cache: CachedNeteasePlaylistDetail)
}

private class ClientNeteasePlaylistSourceGateway(
    private val client: NeteaseClient,
    private val cookieRepo: NeteaseCookieRepository,
    private val cacheRepo: NeteasePlaylistCacheRepository?
) : NeteasePlaylistSourceGateway {
    override fun syncCookiesAndHasLogin(): Boolean = cookieRepo.withCurrentCookies { cookies ->
        client.setPersistedCookies(cookies)
        !cookies["MUSIC_U"].isNullOrBlank()
    }

    override suspend fun getCurrentUserId(): Long = client.getCurrentUserId()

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
    private val gateway: NeteasePlaylistSourceGateway
) {
    constructor(
        client: NeteaseClient,
        cookieRepo: NeteaseCookieRepository,
        cacheRepo: NeteasePlaylistCacheRepository? = null
    ) : this(ClientNeteasePlaylistSourceGateway(client, cookieRepo, cacheRepo))

    fun hasLogin(): Boolean = gateway.syncCookiesAndHasLogin()

    suspend fun fetchPlaylist(
        playlistId: Long,
        previousSignature: String? = null,
        forceRefresh: Boolean = false,
        existingSongsById: Map<Long, SongItem> = emptyMap()
    ): PlaylistSourceFetchResult = withContext(Dispatchers.IO) {
        gateway.syncCookiesAndHasLogin()
        val startedAtMs = System.currentTimeMillis()
        try {
            val raw = gateway.getPlaylistDetail(playlistId)
            val parsed = parseNeteasePlaylistDetail(raw)
                ?: return@withContext parseNeteasePlaylistFailure(raw)
            val rawOrderedIds = parsed.trackIds.ifEmpty { parsed.tracks.map { it.id } }
            if (parsed.trackCount > 0 && rawOrderedIds.size < parsed.trackCount) {
                NPLogger.w(
                    TAG,
                    "NetEase playlist detail incomplete: playlistId=$playlistId, ids=${rawOrderedIds.size}, trackCount=${parsed.trackCount}"
                )
                return@withContext PlaylistSourceFetchResult.Failed(
                    status = PlaylistSyncSourceStatus.INCOMPLETE,
                    message = "incompleteTrackIds=${rawOrderedIds.size}/${parsed.trackCount}"
                )
            }
            val orderedIds = rawOrderedIds.distinct()
            val signature = computeNeteaseTrackIdsSignature(parsed.expectedTrackCount, orderedIds)

            if (!forceRefresh && previousSignature != null && previousSignature == signature) {
                return@withContext PlaylistSourceFetchResult.Unchanged(
                    snapshotSignature = signature,
                    trackCount = orderedIds.size.coerceAtLeast(parsed.tracks.size),
                    displayName = parsed.name.takeIf { it.isNotBlank() },
                    coverUrl = parsed.coverUrl.takeIf { it.isNotBlank() }
                )
            }

            val cached = gateway.readCache(playlistId)
            val cachedById = cached?.tracks.orEmpty().associate { it.id to it.toCanonicalSongItem() }
            val resolvedSongs = resolveTracks(parsed, orderedIds, existingSongsById, cachedById)
            if (orderedIds.isNotEmpty() && resolvedSongs.size < orderedIds.size) {
                NPLogger.w(
                    TAG,
                    "NetEase song detail resolution incomplete: playlistId=$playlistId, resolved=${resolvedSongs.size}/${orderedIds.size}"
                )
                return@withContext PlaylistSourceFetchResult.Failed(
                    status = PlaylistSyncSourceStatus.INCOMPLETE,
                    message = "unresolvedTracks=${orderedIds.size - resolvedSongs.size}"
                )
            }
            gateway.saveCache(
                buildNeteaseCache(
                    playlistId = playlistId,
                    parsed = parsed,
                    orderedIds = orderedIds,
                    tracks = resolvedSongs,
                    savedAtMs = startedAtMs
                )
            )
            PlaylistSourceFetchResult.Updated(
                songs = resolvedSongs,
                snapshotSignature = signature,
                displayName = parsed.name.takeIf { it.isNotBlank() },
                coverUrl = parsed.coverUrl.takeIf { it.isNotBlank() },
                reusedCache = false
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "Fetch NetEase playlist failed: playlistId=$playlistId", error)
            classifyNeteaseException(error)
        }
    }

    suspend fun loadUserPlaylistCandidates(): List<PlaylistSyncSourceCandidate> =
        withContext(Dispatchers.IO) {
            if (!gateway.syncCookiesAndHasLogin()) return@withContext emptyList()
            val userId = gateway.getCurrentUserId()
            val collected = LinkedHashMap<Long, PlaylistSyncSourceCandidate>()
            var offset = 0
            for (pageIndex in 0 until NETEASE_USER_PLAYLIST_MAX_PAGES) {
                val raw = gateway.getUserPlaylists(userId, offset, NETEASE_USER_PLAYLIST_PAGE_SIZE)
                val page = parseNeteaseUserPlaylistCandidatesPage(raw) ?: break
                page.candidates.forEach { candidate ->
                    collected.putIfAbsent(candidate.remoteId, candidate)
                }
                if (!page.hasMore || page.rawCount <= 0) break
                offset += page.rawCount
            }
            collected.values.toList()
        }

    private suspend fun resolveTracks(
        parsed: ParsedNeteasePlaylist,
        orderedIds: List<Long>,
        existingSongsById: Map<Long, SongItem>,
        cachedById: Map<Long, SongItem>
    ): List<SongItem> {
        if (orderedIds.isEmpty()) return parsed.tracks
        val known = LinkedHashMap<Long, SongItem>(orderedIds.size)
        cachedById.forEach { (id, song) -> known[id] = song }
        existingSongsById.forEach { (id, song) -> known[id] = song }
        parsed.tracks.forEach { song -> known[song.id] = song }

        val missingIds = orderedIds.filterNot { it in known }
        if (missingIds.isNotEmpty()) {
            val fetched = fetchMissingSongDetails(missingIds)
            fetched.forEach { song -> known[song.id] = song }
        }
        return orderedIds.mapNotNull { known[it] }
    }

    private suspend fun fetchMissingSongDetails(missingIds: List<Long>): List<SongItem> = coroutineScope {
        val batches = missingIds.chunked(NETEASE_SOURCE_SONG_DETAIL_BATCH_SIZE)
        val responses = batches.mapIndexed { index, ids ->
            async { index to gateway.getSongDetail(ids) }
        }.awaitAll().sortedBy { it.first }
        buildList {
            responses.forEach { (_, raw) ->
                val root = JSONObject(raw)
                val code = root.optInt("code", -1)
                if (code != 200) throw NeteaseApiException(code, root.optString("message", "code $code"))
                addAll(parseNeteaseTracksArray(root.optJSONArray("songs")))
            }
        }
    }
}

private data class ParsedNeteasePlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val playCount: Long,
    val trackCount: Int,
    val tracks: List<SongItem>,
    val trackIds: List<Long>
) {
    val expectedTrackCount: Int
        get() = when {
            trackCount > 0 -> trackCount
            trackIds.isNotEmpty() -> trackIds.size
            else -> tracks.size
        }
}

private fun parseNeteasePlaylistDetail(raw: String): ParsedNeteasePlaylist? {
    val root = JSONObject(raw)
    if (root.optInt("code", -1) != 200) return null
    val pl = root.optJSONObject("playlist") ?: return null
    return ParsedNeteasePlaylist(
        id = pl.optLong("id", 0L),
        name = pl.optString("name", ""),
        coverUrl = pl.optString("coverImgUrl", "").replaceFirst("http://", "https://"),
        playCount = pl.optLong("playCount", 0L),
        trackCount = pl.optInt("trackCount", 0),
        tracks = parseNeteaseTracksArray(pl.optJSONArray("tracks")),
        trackIds = parseNeteaseTrackIdsArray(pl.optJSONArray("trackIds"))
    )
}

private fun parseNeteasePlaylistFailure(raw: String): PlaylistSourceFetchResult.Failed {
    val root = runCatching { JSONObject(raw) }.getOrNull()
    val code = root?.optInt("code", -1) ?: -1
    val message = root?.optString("message", "").orEmpty().ifBlank { "code $code" }
    val status = when (code) {
        301, 401 -> PlaylistSyncSourceStatus.AUTH_REQUIRED
        404 -> PlaylistSyncSourceStatus.NOT_FOUND
        200 -> PlaylistSyncSourceStatus.NOT_FOUND
        else -> PlaylistSyncSourceStatus.FAILED
    }
    return PlaylistSourceFetchResult.Failed(status = status, message = message)
}

private fun classifyNeteaseException(error: Exception): PlaylistSourceFetchResult.Failed {
    val status = when {
        error is NeteaseApiException && (error.code == 301 || error.code == 401) ->
            PlaylistSyncSourceStatus.AUTH_REQUIRED
        error is NeteaseApiException && error.code == 404 ->
            PlaylistSyncSourceStatus.NOT_FOUND
        error is IOException -> PlaylistSyncSourceStatus.NETWORK_ERROR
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
        if (id != 0L) ids.add(id)
    }
    return ids
}

private fun parseCanonicalNeteaseSong(t: JSONObject): SongItem? {
    val id = t.optLong("id", 0L)
    val name = t.optString("name", "")
    if (id == 0L || name.isBlank()) return null
    val artistItems = parseNeteaseArtistSummaries(t.optJSONArray("ar"))
    val al = t.optJSONObject("al") ?: t.optJSONObject("album") ?: JSONObject()
    val cover = al.optString("picUrl", "")
        .trim()
        .replaceFirst("http://", "https://")
        .takeIf { it.isNotEmpty() }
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

private data class ParsedNeteaseCandidatesPage(
    val candidates: List<PlaylistSyncSourceCandidate>,
    val rawCount: Int,
    val hasMore: Boolean
)

private fun parseNeteaseUserPlaylistCandidatesPage(raw: String): ParsedNeteaseCandidatesPage? {
    val root = JSONObject(raw)
    if (root.optInt("code", -1) != 200) return null
    val array = root.optJSONArray("playlist") ?: return null
    val list = ArrayList<PlaylistSyncSourceCandidate>(array.length())
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val id = item.optLong("id", 0L)
        val name = item.optString("name", "")
        if (id <= 0L || name.isBlank()) continue
        val creator = item.optJSONObject("creator")?.optString("nickname", "").orEmpty()
        list.add(
            PlaylistSyncSourceCandidate(
                sourceType = PlaylistSyncSourceType.NETEASE_PLAYLIST,
                remoteId = id,
                displayName = name,
                coverUrl = item.optString("coverImgUrl", "")
                    .replaceFirst("http://", "https://")
                    .takeIf { it.isNotBlank() },
                trackCount = item.optInt("trackCount", 0),
                subtitle = creator
            )
        )
    }
    return ParsedNeteaseCandidatesPage(
        candidates = list,
        rawCount = array.length(),
        hasMore = root.optBoolean("more", false)
    )
}

internal fun parseNeteaseUserPlaylistCandidates(raw: String): List<PlaylistSyncSourceCandidate> =
    parseNeteaseUserPlaylistCandidatesPage(raw)?.candidates.orEmpty()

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
        append(parsed.expectedTrackCount)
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
