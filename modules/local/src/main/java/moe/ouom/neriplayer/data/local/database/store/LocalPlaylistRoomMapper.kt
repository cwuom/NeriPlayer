package moe.ouom.neriplayer.data.local.database.store

import moe.ouom.neriplayer.data.local.database.store.stats.toDomain
import moe.ouom.neriplayer.data.local.database.store.stats.toTrackEntity


import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.sync.mapping.toSongItem

import com.google.gson.Gson
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.entity.LOCAL_PLAYLIST_PAYLOAD_SCHEMA_VERSION
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistEntity
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaylistMemberEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaylistMemberTokenEntity
import moe.ouom.neriplayer.data.local.database.entity.TrackEntity
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.model.sync.normalizedSyncCausalTokens

internal data class LocalPlaylistRoomSnapshot(
    val playlists: List<LocalPlaylistEntity>,
    val tracks: List<TrackEntity>,
    val members: List<PlaylistMemberEntity>,
    val memberTokens: List<PlaylistMemberTokenEntity>,
    val migrationMetadata: List<MigrationMetadataEntity>
)

internal data class LocalPlaylistRoomValidationResult(
    val equivalent: Boolean,
    val playlistCount: Int,
    val memberCount: Int,
    val firstMismatch: String?
)

internal data class LocalPlaylistMemberPosition(
    val playlistId: Long,
    val identityKey: String,
    val displayPosition: Int
)

/**
 * 成员行和歌曲行都带着整首歌的 JSON。这里只记下怎样生成，取到哪一行才生成哪一行，
 * 大曲库恢复或首次同步时不会把所有歌词的 JSON 同时留在内存里。
 */
internal class LocalPlaylistPendingRows<T> : AbstractList<T>() {
    private val rows = ArrayList<() -> T>()

    override val size: Int get() = rows.size

    override fun get(index: Int): T = rows[index]()

    fun add(row: () -> T) {
        rows += row
    }
}

internal class LocalPlaylistRoomWriteSet {
    val playlists = ArrayList<LocalPlaylistEntity>()
    val removedPlaylistIds = ArrayList<Long>()
    val removedMembers = LinkedHashMap<Long, MutableList<String>>()
    val members = LocalPlaylistPendingRows<PlaylistMemberEntity>()
    val positions = ArrayList<LocalPlaylistMemberPosition>()
    val removedTokens = ArrayList<PlaylistMemberTokenEntity>()
    val memberTokens = ArrayList<PlaylistMemberTokenEntity>()
    val tracks = LocalPlaylistPendingRows<TrackEntity>()
    val orphanCandidates = linkedSetOf<String>()
    val touchedTrackIdentities = linkedSetOf<String>()
    var domainChanged = false
}

internal class LocalPlaylistRoomMapper(
    private val gson: Gson = Gson()
) {
    fun toWriteSet(previous: List<LocalPlaylist>, next: List<LocalPlaylist>): LocalPlaylistRoomWriteSet {
        val changes = LocalPlaylistRoomWriteSet()
        val previousPlaylists = PreviousPlaylists(previous)
        appendRemovedPlaylists(previous, next, changes)
        val changedPlaylists = previousPlaylists.changedIn(next)
        changedPlaylists.forEach { (position, playlist) ->
            appendPlaylistChanges(previousPlaylists, playlist, position, changes)
        }
        changes.domainChanged = changedPlaylists.isNotEmpty() || changes.removedPlaylistIds.isNotEmpty()
        appendFirstTrackCandidates(changedPlaylists.map { it.value }, changes)
        return changes
    }

    private class PreviousPlaylists(previous: List<LocalPlaylist>) {
        private val byId = previous.associateBy(LocalPlaylist::id)
        private val positions = previous.withIndex().associate { it.value.id to it.index }

        operator fun get(id: Long): LocalPlaylist? = byId[id]

        fun positionOf(id: Long): Int = positions.getValue(id)

        fun changedIn(next: List<LocalPlaylist>): List<IndexedValue<LocalPlaylist>> =
            next.withIndex().filter { (position, playlist) ->
                byId[playlist.id] != playlist || positions[playlist.id] != position
            }
    }

    private fun appendRemovedPlaylists(
        previous: List<LocalPlaylist>,
        next: List<LocalPlaylist>,
        changes: LocalPlaylistRoomWriteSet
    ) {
        val nextIds = next.mapTo(hashSetOf(), LocalPlaylist::id)
        previous.filter { it.id !in nextIds }.forEach { playlist ->
            changes.removedPlaylistIds += playlist.id
            playlist.songs.forEach { changes.orphanCandidates += it.stableKey() }
        }
    }

    private fun appendPlaylistChanges(
        previousPlaylists: PreviousPlaylists,
        playlist: LocalPlaylist,
        position: Int,
        changes: LocalPlaylistRoomWriteSet
    ) {
        val old = previousPlaylists[playlist.id]
        val header = playlist.toEntity(position)
        if (old?.toEntity(previousPlaylists.positionOf(playlist.id)) != header) changes.playlists += header
        appendMemberChanges(playlist.id, old?.songs.orEmpty(), playlist.songs, changes)
    }

    private fun appendMemberChanges(
        playlistId: Long,
        previous: List<SongItem>,
        next: List<SongItem>,
        changes: LocalPlaylistRoomWriteSet
    ) {
        if (sameOrderedIdentities(previous, next)) {
            next.forEachIndexed { position, song ->
                if (previous[position] != song) {
                    appendMemberUpdate(playlistId, song.stableKey(), previous[position], position, song, position, changes)
                }
            }
            return
        }
        val remaining = previous.withIndex().associateByTo(linkedMapOf()) { it.value.stableKey() }
        next.forEachIndexed { position, song ->
            val identityKey = song.stableKey()
            val old = remaining.remove(identityKey)
            appendMemberUpdate(playlistId, identityKey, old?.value, old?.index, song, position, changes)
        }
        remaining.forEach { (identityKey, _) ->
            changes.removedMembers.getOrPut(playlistId) { ArrayList() } += identityKey
            changes.orphanCandidates += identityKey
        }
    }

    private fun sameOrderedIdentities(previous: List<SongItem>, next: List<SongItem>): Boolean {
        if (previous.size != next.size) return false
        return previous.indices.all { index ->
            previous[index] == next[index] || previous[index].stableKey() == next[index].stableKey()
        }
    }

    private fun appendMemberUpdate(
        playlistId: Long,
        identityKey: String,
        previous: SongItem?,
        previousPosition: Int?,
        next: SongItem,
        nextPosition: Int,
        changes: LocalPlaylistRoomWriteSet
    ) {
        val samePayload = previous == next ||
            previous?.withoutTransientDatabaseState() == next.withoutTransientDatabaseState()
        if (!samePayload) {
            changes.members.add { next.toMemberEntity(playlistId, identityKey, nextPosition) }
            changes.touchedTrackIdentities += identityKey
            appendTokenChanges(playlistId, identityKey, previous, next, changes)
        } else if (previousPosition != nextPosition) {
            changes.positions += LocalPlaylistMemberPosition(playlistId, identityKey, nextPosition)
        }
    }

    private fun appendTokenChanges(
        playlistId: Long,
        identityKey: String,
        previous: SongItem?,
        next: SongItem,
        changes: LocalPlaylistRoomWriteSet
    ) {
        val oldTokens = previous?.syncMembershipTokens.normalizedSyncCausalTokens()
        val nextTokens = next.syncMembershipTokens.normalizedSyncCausalTokens()
        if (oldTokens == nextTokens) return
        val nextSet = nextTokens.toHashSet()
        oldTokens.forEachIndexed { index, token ->
            if (token !in nextSet) changes.removedTokens += token.toEntity(playlistId, identityKey, index)
        }
        val oldPositions = oldTokens.withIndex().associate { it.value to it.index }
        nextTokens.forEachIndexed { index, token ->
            if (oldPositions[token] != index) changes.memberTokens += token.toEntity(playlistId, identityKey, index)
        }
    }

    private fun SyncCausalToken.toEntity(playlistId: Long, identityKey: String, index: Int) =
        PlaylistMemberTokenEntity(playlistId, identityKey, deviceId, counter, index)

    private fun appendFirstTrackCandidates(playlists: List<LocalPlaylist>, changes: LocalPlaylistRoomWriteSet) {
        val remaining = changes.touchedTrackIdentities.toMutableSet()
        if (remaining.isEmpty()) return
        for (playlist in playlists) {
            for (song in playlist.songs) {
                val identityKey = song.stableKey()
                if (remaining.remove(identityKey)) changes.tracks.add { song.toTrackEntity(identityKey) }
                if (remaining.isEmpty()) return
            }
        }
    }

    fun toSnapshot(
        playlists: List<LocalPlaylist>,
        sourceDigest: String? = null,
        now: Long = System.currentTimeMillis()
    ): LocalPlaylistRoomSnapshot {
        val trackMap = LinkedHashMap<String, TrackEntity>()
        val playlistEntities = ArrayList<LocalPlaylistEntity>(playlists.size)
        val memberEntities = ArrayList<PlaylistMemberEntity>()
        val tokenEntities = ArrayList<PlaylistMemberTokenEntity>()

        playlists.forEachIndexed { playlistIndex, playlist ->
            playlistEntities += playlist.toEntity(playlistIndex)
            playlist.songs.forEachIndexed { songIndex, song ->
                val identity = song.identity()
                val identityKey = identity.stableKey()
                trackMap.getOrPut(identityKey) { song.toTrackEntity(identityKey) }
                memberEntities += song.toMemberEntity(
                    playlistId = playlist.id,
                    identityKey = identityKey,
                    displayPosition = songIndex
                )
                song.syncMembershipTokens
                    .normalizedSyncCausalTokens()
                    .forEachIndexed { tokenIndex, token ->
                        tokenEntities += PlaylistMemberTokenEntity(
                            playlistId = playlist.id,
                            identityKey = identityKey,
                            deviceId = token.deviceId,
                            counter = token.counter,
                            tokenIndex = tokenIndex
                        )
                    }
            }
        }

        return LocalPlaylistRoomSnapshot(
            playlists = playlistEntities,
            tracks = trackMap.values.toList(),
            members = memberEntities,
            memberTokens = tokenEntities,
            migrationMetadata = buildMigrationMetadata(sourceDigest, now)
        )
    }

    fun toDomain(
        playlists: List<LocalPlaylistEntity>,
        tracks: List<TrackEntity>,
        members: List<PlaylistMemberEntity>,
        memberTokens: List<PlaylistMemberTokenEntity>
    ): List<LocalPlaylist> {
        val tracksByIdentity = tracks.associateBy(TrackEntity::identityKey)
        val membersByPlaylist = members.groupBy(PlaylistMemberEntity::playlistId)
        val tokensByPlaylist = memberTokens.groupBy(PlaylistMemberTokenEntity::playlistId)
        return playlists
            .sortedWith(compareBy<LocalPlaylistEntity> { it.displayPosition }.thenBy { it.playlistId })
            .map { playlist ->
                val own = membersByPlaylist[playlist.playlistId].orEmpty()
                toDomain(playlist, own, decodeMembers(own), tracksByIdentity, tokensByPlaylist[playlist.playlistId].orEmpty())
            }
    }

    /** 以身份键索引的成员歌曲，读不懂的成员不在结果里 */
    fun decodeMembers(members: List<PlaylistMemberEntity>): Map<String, SongItem> = buildMap(members.size) {
        members.forEach { member -> decodeSong(member.memberPayloadJson)?.let { put(member.identityKey, it) } }
    }

    fun toDomain(
        playlist: LocalPlaylistEntity,
        members: List<PlaylistMemberEntity>,
        songs: Map<String, SongItem>,
        tracks: Map<String, TrackEntity>,
        memberTokens: List<PlaylistMemberTokenEntity>
    ): LocalPlaylist {
        val tokensByMember = memberTokens.groupBy(PlaylistMemberTokenEntity::identityKey)
        val ordered = members.sortedWith(
            compareBy<PlaylistMemberEntity> { it.displayPosition }
                .thenByDescending { it.addedAt }
                .thenBy { it.orderTieBreak }
                .thenBy { it.identityKey }
        )
        return LocalPlaylist(
            id = playlist.playlistId,
            name = playlist.name,
            songs = ordered.mapNotNullTo(mutableListOf()) { member ->
                member.toSongItemOrNull(
                    payload = songs[member.identityKey] ?: tracks[member.identityKey]?.let { decodeSong(it.durablePayloadJson) },
                    tokens = tokensByMember[member.identityKey].orEmpty()
                )
            },
            modifiedAt = playlist.modifiedAt,
            customCoverUrl = playlist.customCoverUrl,
            songOrderVersion = playlist.songOrderVersion
        )
    }

    fun validateRoundTrip(playlists: List<LocalPlaylist>): LocalPlaylistRoomValidationResult {
        val snapshot = toSnapshot(playlists)
        val roundTrip = toDomain(
            playlists = snapshot.playlists,
            tracks = snapshot.tracks,
            members = snapshot.members,
            memberTokens = snapshot.memberTokens
        )
        val expected = playlists.map { playlist ->
            playlist.copy(
                songs = playlist.songs.mapTo(mutableListOf()) { song ->
                    song.copy(
                        streamUrl = null,
                        syncMembershipTokens = song.syncMembershipTokens.normalizedSyncCausalTokens()
                    )
                }
            )
        }
        return LocalPlaylistRoomValidationResult(
            equivalent = expected == roundTrip,
            playlistCount = snapshot.playlists.size,
            memberCount = snapshot.members.size,
            firstMismatch = firstMismatch(expected, roundTrip)
        )
    }

    private fun LocalPlaylist.toEntity(displayPosition: Int): LocalPlaylistEntity {
        return LocalPlaylistEntity(
            playlistId = id,
            name = name,
            displayPosition = displayPosition,
            customCoverUrl = customCoverUrl,
            modifiedAt = modifiedAt,
            songOrderVersion = songOrderVersion,
            isSystem = id < 0L
        )
    }

    private fun SongItem.toTrackEntity(identityKey: String): TrackEntity {
        val identity = identity()
        return TrackEntity(
            identityKey = identityKey,
            identityId = identity.id,
            identityAlbum = identity.album,
            identityMediaUri = identity.mediaUri,
            songId = id,
            name = name,
            artist = artist,
            album = album,
            albumId = albumId,
            durationMs = durationMs,
            coverUrl = coverUrl,
            mediaUri = mediaUri,
            channelId = channelId,
            audioId = audioId,
            subAudioId = subAudioId,
            sourceStableKey = sourceStableKey,
            localFileName = localFileName,
            localFilePath = localFilePath,
            payloadSchemaVersion = LOCAL_PLAYLIST_PAYLOAD_SCHEMA_VERSION,
            durablePayloadJson = gson.toJson(withoutTransientDatabaseState())
        )
    }

    private fun SongItem.toMemberEntity(
        playlistId: Long,
        identityKey: String,
        displayPosition: Int
    ): PlaylistMemberEntity {
        return PlaylistMemberEntity(
            playlistId = playlistId,
            identityKey = identityKey,
            displayPosition = displayPosition,
            addedAt = addedAt,
            orderTieBreak = displayPosition,
            playlistContextId = playlistContextId,
            memberPayloadSchemaVersion = LOCAL_PLAYLIST_PAYLOAD_SCHEMA_VERSION,
            memberPayloadJson = gson.toJson(withoutTransientDatabaseState())
        )
    }

    // An undecodable member is left untouched in Room so a fixed or newer app can still read it.
    private fun PlaylistMemberEntity.toSongItemOrNull(
        payload: SongItem?,
        tokens: List<PlaylistMemberTokenEntity>
    ): SongItem? {
        if (payload == null) {
            NPLogger.w(TAG, "Skipping undecodable member $identityKey of playlist $playlistId")
            return null
        }
        return payload.copy(
            addedAt = addedAt,
            playlistContextId = playlistContextId,
            syncMembershipTokens = tokens
                .sortedWith(
                    compareBy<PlaylistMemberTokenEntity> { it.tokenIndex }
                        .thenBy { it.deviceId }
                        .thenBy { it.counter }
                )
                .map { token ->
                    SyncCausalToken(
                        deviceId = token.deviceId,
                        counter = token.counter
                    )
                },
            streamUrl = null
        )
    }

    /** 同一首歌常在多个歌单里，相同的歌词解析出来就共用一份 */
    private fun decodeSong(payload: String): SongItem? {
        val song = runCatching { gson.fromJson(payload, SongItem::class.java) }.getOrNull() ?: return null
        return song.copy(
            matchedLyric = SyncLyricTexts.share(song.matchedLyric),
            matchedTranslatedLyric = SyncLyricTexts.share(song.matchedTranslatedLyric),
            matchedRomanizedLyric = SyncLyricTexts.share(song.matchedRomanizedLyric),
            originalLyric = SyncLyricTexts.share(song.originalLyric),
            originalTranslatedLyric = SyncLyricTexts.share(song.originalTranslatedLyric),
            originalRomanizedLyric = SyncLyricTexts.share(song.originalRomanizedLyric)
        )
    }

    private fun SongItem.withoutTransientDatabaseState(): SongItem {
        return copy(streamUrl = null)
    }

    private fun buildMigrationMetadata(
        sourceDigest: String?,
        now: Long
    ): List<MigrationMetadataEntity> {
        return buildList {
            add(
                MigrationMetadataEntity(
                    key = "local_playlist_import_schema",
                    value = LOCAL_PLAYLIST_PAYLOAD_SCHEMA_VERSION.toString(),
                    updatedAt = now
                )
            )
            add(
                MigrationMetadataEntity(
                    key = "local_playlist_cutover_state",
                    value = "shadow",
                    updatedAt = now
                )
            )
            sourceDigest?.let { digest ->
                add(
                    MigrationMetadataEntity(
                        key = "local_playlist_source_digest",
                        value = digest,
                        updatedAt = now
                    )
                )
            }
        }
    }

    private fun firstMismatch(
        expected: List<LocalPlaylist>,
        actual: List<LocalPlaylist>
    ): String? {
        if (expected == actual) return null
        if (expected.size != actual.size) {
            return "playlist count expected=${expected.size} actual=${actual.size}"
        }
        expected.zip(actual).forEachIndexed { index, (left, right) ->
            if (left != right) return "playlist[$index] expected=$left actual=$right"
        }
        return "unknown mismatch"
    }

    private data class PlaylistMemberKey(
        val playlistId: Long,
        val identityKey: String
    )

    private companion object {
        const val TAG = "LocalPlaylistRoomMapper"
    }
}
