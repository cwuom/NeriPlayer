package moe.ouom.neriplayer.core.player.persistence

import androidx.room.withTransaction
import com.google.gson.JsonParseException
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.data.model.lyrics.LyricSyncPersistence
import moe.ouom.neriplayer.data.model.lyrics.readLyricSyncPersistence
import moe.ouom.neriplayer.data.model.lyrics.toPersistenceJson
import moe.ouom.neriplayer.data.model.SongTextPool
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PersistedSongItem
import moe.ouom.neriplayer.data.model.playback.PersistedState
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.PlaybackQueueDao
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.local.database.entity.PLAYBACK_QUEUE_MAIN
import moe.ouom.neriplayer.data.local.database.entity.PLAYBACK_QUEUE_SHUFFLE_RESTORE
import moe.ouom.neriplayer.data.local.database.entity.PLAYBACK_QUEUE_STATE_ID
import moe.ouom.neriplayer.data.local.database.entity.PlaybackQueueSongEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaybackQueueStateEntity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport

/** 保存下来的队列里的一行；[beforeShuffle] 是随机播放前的那份队列 */
class PersistedQueueSong(val beforeShuffle: Boolean, val position: Int, val song: PersistedSongItem)

internal interface PlaybackQueueStateStore {
    suspend fun replaceSnapshot(
        state: PersistedState,
        now: Long
    )

    /** 只重写 [songs] 这几行和播放状态，其余的行仍是上次保存的样子 */
    suspend fun updateSongs(
        songs: List<PersistedQueueSong>,
        state: PersistedPlaybackState,
        shuffleRestoreIndex: Int?,
        now: Long
    )

    /** 队列内容不变时只写播放状态这一行 */
    suspend fun updatePlaybackState(
        state: PersistedPlaybackState,
        shuffleRestoreIndex: Int?,
        now: Long
    )

    suspend fun clear(now: Long)

    suspend fun markLegacyJsonPrimary(now: Long)
}

data class PlaybackQueueRoomSnapshot(
    val state: PersistedState,
    val updatedAt: Long
)

class PlaybackQueueRoomStore(
    private val database: NeriUserDataDatabase
) : PlaybackQueueStateStore {
    suspend fun isRoomPrimary(): Boolean {
        return database.syncMetadataDao()
            .getMigrationMetadata(CUTOVER_STATE_METADATA_KEY)
            ?.value == ROOM_PRIMARY_STATE
    }

    suspend fun readIfRoomPrimary(): PersistedState? {
        return readSnapshotIfRoomPrimary()?.state
    }

    suspend fun readSnapshotIfRoomPrimary(): PlaybackQueueRoomSnapshot? {
        if (!isRoomPrimary()) {
            return null
        }
        return readSnapshot()
    }

    suspend fun replaceSnapshot(state: PersistedState) {
        replaceSnapshot(state, System.currentTimeMillis())
    }

    override suspend fun replaceSnapshot(
        state: PersistedState,
        now: Long
    ) {
        database.withTransaction {
            val dao = database.playbackQueueDao()
            dao.deleteSongs()
            dao.upsertSongs(
                state.playlist.mapIndexed { position, song ->
                    song.toEntity(PLAYBACK_QUEUE_MAIN, position)
                } + state.shuffleRestorePlaylist.orEmpty().mapIndexed { position, song ->
                    song.toEntity(PLAYBACK_QUEUE_SHUFFLE_RESTORE, position)
                }
            )
            dao.upsertState(state.toEntity(now))
            markRoomPrimary(now)
        }
    }

    override suspend fun updateSongs(
        songs: List<PersistedQueueSong>,
        state: PersistedPlaybackState,
        shuffleRestoreIndex: Int?,
        now: Long
    ) {
        database.withTransaction {
            database.playbackQueueDao().upsertSongs(
                songs.map { row ->
                    row.song.toEntity(if (row.beforeShuffle) PLAYBACK_QUEUE_SHUFFLE_RESTORE else PLAYBACK_QUEUE_MAIN, row.position)
                }
            )
            updatePlaybackState(state, shuffleRestoreIndex, now)
        }
    }

    override suspend fun updatePlaybackState(
        state: PersistedPlaybackState,
        shuffleRestoreIndex: Int?,
        now: Long
    ) {
        database.withTransaction {
            database.playbackQueueDao().upsertState(
                state.toEntity(
                    now = now,
                    shuffleRestoreIndex = shuffleRestoreIndex.takeIf { state.shuffleEnabled == true }
                )
            )
            markRoomPrimary(now)
        }
    }

    suspend fun clear() {
        clear(System.currentTimeMillis())
    }

    override suspend fun clear(now: Long) {
        database.withTransaction {
            database.playbackQueueDao().deleteState()
            database.playbackQueueDao().deleteSongs()
            markRoomPrimary(now)
        }
    }

    suspend fun markLegacyJsonPrimary() {
        markLegacyJsonPrimary(System.currentTimeMillis())
    }

    override suspend fun markLegacyJsonPrimary(now: Long) {
        database.syncMetadataDao().upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = CUTOVER_STATE_METADATA_KEY,
                value = LEGACY_JSON_STATE,
                updatedAt = now
            )
        )
    }

    private suspend fun readSnapshot(): PlaybackQueueRoomSnapshot? {
        return database.withTransaction {
            val dao = database.playbackQueueDao()
            val state = dao.getState() ?: return@withTransaction null
            val texts = SongTextPool()
            PlaybackQueueRoomSnapshot(
                state = PersistedState(
                    playlist = dao.readQueue(PLAYBACK_QUEUE_MAIN, texts),
                    index = state.currentIndex,
                    mediaUrl = state.mediaUrl,
                    positionMs = state.positionMs,
                    shouldResumePlayback = state.shouldResumePlayback,
                    repeatMode = state.repeatMode,
                    shuffleEnabled = state.shuffleEnabled,
                    shuffleRestorePlaylist = if (state.shuffleEnabled == true) {
                        dao.readQueue(PLAYBACK_QUEUE_SHUFFLE_RESTORE, texts)
                    } else {
                        null
                    },
                    shuffleRestoreIndex = state.shuffleRestoreIndex,
                    heartbeatMode = state.heartbeatMode,
                    heartbeatInsertedKeys = state.readHeartbeatKeys()
                ),
                updatedAt = state.updatedAt
            )
        }
    }

    /** 读一页换一页，相同的文字换页前就合并掉，内存里不会同时有整个队列的原始行；随机播放前的队列是同一批歌，也用 [texts] */
    private suspend fun PlaybackQueueDao.readQueue(queueId: String, texts: SongTextPool): List<PersistedSongItem> {
        val songs = ArrayList<PersistedSongItem>()
        var afterPosition = -1
        do {
            val page = getSongPage(queueId, afterPosition, QUEUE_READ_PAGE_SIZE)
            page.mapTo(songs) { it.toPersistedSong(texts) }
            afterPosition = page.lastOrNull()?.position ?: afterPosition
        } while (page.size == QUEUE_READ_PAGE_SIZE)
        return songs
    }

    private suspend fun markRoomPrimary(now: Long) {
        database.syncMetadataDao().upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = CUTOVER_STATE_METADATA_KEY,
                value = ROOM_PRIMARY_STATE,
                updatedAt = now
            )
        )
    }

    companion object {
        const val CUTOVER_STATE_METADATA_KEY = "playback_queue_cutover_state"
        const val ROOM_PRIMARY_STATE = "room_primary"
        const val LEGACY_JSON_STATE = "legacy_json"
        private const val QUEUE_READ_PAGE_SIZE = 100
    }
}

private fun PersistedSongItem.toEntity(
    queueId: String,
    position: Int
): PlaybackQueueSongEntity {
    return PlaybackQueueSongEntity(
        queueId = queueId,
        position = position,
        id = id,
        name = name,
        subtitle = subtitle,
        artist = artist,
        album = album,
        albumId = albumId,
        durationMs = durationMs,
        coverUrl = coverUrl,
        mediaUri = mediaUri,
        matchedLyric = matchedLyric,
        matchedTranslatedLyric = matchedTranslatedLyric,
        matchedLyricSource = matchedLyricSource?.name,
        matchedSongId = matchedSongId,
        userLyricOffsetMs = userLyricOffsetMs,
        customCoverUrl = customCoverUrl,
        customName = customName,
        customArtist = customArtist,
        originalName = originalName,
        originalArtist = originalArtist,
        originalCoverUrl = originalCoverUrl,
        originalLyric = originalLyric,
        originalTranslatedLyric = originalTranslatedLyric,
        localFileName = localFileName,
        localFilePath = localFilePath,
        channelId = channelId,
        audioId = audioId,
        subAudioId = subAudioId,
        playlistContextId = playlistContextId,
        streamUrl = streamUrl,
        explicitLocalSourceReference = LocalSongSupport.validExplicitLocalSourceReference(
            localFilePath, mediaUri, explicitLocalSourceReference
        ),
        lyricSyncPayloadJson = LyricSyncPersistence(
            revision = lyricSyncRevision, edited = lyricSyncEdited,
            romanized = matchedRomanizedLyric, originalRomanized = originalRomanizedLyric, modInfo = modInfo
        ).toPersistenceJson()
    )
}

private fun PlaybackQueueSongEntity.toPersistedSong(texts: SongTextPool): PersistedSongItem {
    val lyrics = readLyricSyncPersistence(lyricSyncPayloadJson)
    return PersistedSongItem(
        id = id,
        name = texts.share(name),
        subtitle = texts.shareOrNull(subtitle),
        artist = texts.share(artist),
        album = texts.share(album),
        albumId = albumId,
        durationMs = durationMs,
        coverUrl = texts.shareOrNull(coverUrl),
        mediaUri = texts.shareOrNull(mediaUri),
        matchedLyric = texts.shareLyric(matchedLyric),
        matchedTranslatedLyric = texts.shareLyric(matchedTranslatedLyric),
        matchedRomanizedLyric = texts.shareLyric(lyrics.romanized),
        originalRomanizedLyric = texts.shareLyric(lyrics.originalRomanized),
        lyricSyncRevision = lyrics.revision,
        lyricSyncEdited = lyrics.edited,
        matchedLyricSource = matchedLyricSource?.let { value ->
            runCatching { MusicPlatform.valueOf(value) }.getOrNull()
        },
        matchedSongId = texts.shareOrNull(matchedSongId),
        userLyricOffsetMs = userLyricOffsetMs,
        customCoverUrl = texts.shareOrNull(customCoverUrl),
        customName = texts.shareOrNull(customName),
        customArtist = texts.shareOrNull(customArtist),
        originalName = texts.shareOrNull(originalName),
        originalArtist = texts.shareOrNull(originalArtist),
        originalCoverUrl = texts.shareOrNull(originalCoverUrl),
        originalLyric = texts.shareLyric(originalLyric),
        originalTranslatedLyric = texts.shareLyric(originalTranslatedLyric),
        localFileName = texts.shareOrNull(localFileName),
        localFilePath = texts.shareOrNull(localFilePath),
        channelId = texts.shareOrNull(channelId),
        audioId = texts.shareOrNull(audioId),
        subAudioId = texts.shareOrNull(subAudioId),
        playlistContextId = texts.shareOrNull(playlistContextId),
        streamUrl = texts.shareOrNull(streamUrl),
        explicitLocalSourceReference = texts.shareOrNull(
            LocalSongSupport.validExplicitLocalSourceReference(localFilePath, mediaUri, explicitLocalSourceReference)
        ),
        modInfo = texts.shareOrNull(lyrics.modInfo)
    )
}

private fun PlaybackQueueStateEntity.readHeartbeatKeys(): List<String>? {
    val json = heartbeatInsertedKeysJson ?: return null
    return try {
        playbackStateGson.fromJson(json, Array<String?>::class.java)?.filterNotNull()
    } catch (_: JsonParseException) {
        // 归属损坏时保留整张队列，避免关心动时误删歌曲
        null
    }
}

private fun PersistedState.toEntity(now: Long): PlaybackQueueStateEntity =
    toPlaybackState().toEntity(now, shuffleRestoreIndex)

private fun PersistedPlaybackState.toEntity(
    now: Long,
    shuffleRestoreIndex: Int? = null
): PlaybackQueueStateEntity {
    return PlaybackQueueStateEntity(
        id = PLAYBACK_QUEUE_STATE_ID,
        currentIndex = index,
        mediaUrl = mediaUrl,
        positionMs = positionMs,
        shouldResumePlayback = shouldResumePlayback,
        repeatMode = repeatMode,
        shuffleEnabled = shuffleEnabled,
        shuffleRestoreIndex = shuffleRestoreIndex,
        updatedAt = now,
        heartbeatMode = heartbeatMode,
        heartbeatInsertedKeysJson = heartbeatInsertedKeys?.takeIf { heartbeatMode == HeartbeatMode.ON }
            ?.let { playbackStateGson.toJson(it) }
    )
}
