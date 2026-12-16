package moe.ouom.neriplayer.data.local.playlist.persistence

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStorage
import moe.ouom.neriplayer.data.local.playlist.ParsedPlaylistCandidate
import moe.ouom.neriplayer.data.local.playlist.PlaylistLoadResult
import moe.ouom.neriplayer.data.local.playlist.validateLocalPlaylistJson
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal class LocalPlaylistLegacyStorage(
    private val storage: LocalPlaylistStorage,
    private val gson: Gson,
    private val writePolicy: LocalPlaylistWritePolicy,
    private val normalization: LocalPlaylistNormalization
) {
    fun readStoredPlaylists(): PlaylistLoadResult {
        val primaryText = runCatching(storage::readPrimary).getOrElse { error ->
            NPLogger.e("LocalPlaylistRepo", "Failed to read primary playlist storage", error)
            writePolicy.preserveBackup()
            throw IOException("Legacy playlist primary storage is unreadable", error)
        }
        if (primaryText == null) {
            return recoverFromBackupOrEmpty(primaryWasCorrupt = false, allowEmptyMigrationWrite = true)
        }
        val primaryParsed = parsePlaylists(primaryText, "primary")
            ?: return recoverFromBackupOrEmpty(primaryWasCorrupt = true, allowEmptyMigrationWrite = false)
        return toLoadResult(primaryParsed, allowMigrationWrite = true)
    }

    private fun recoverFromBackupOrEmpty(
        primaryWasCorrupt: Boolean,
        allowEmptyMigrationWrite: Boolean
    ): PlaylistLoadResult {
        val recovered = recoverFromBackup(primaryWasCorrupt)
        if (recovered != null) return recovered
        NPLogger.w("LocalPlaylistRepo", "No stored playlists could be read, starting empty: primaryCorrupt=$primaryWasCorrupt")
        val corruptPrimaryPreserved = primaryWasCorrupt && !writePolicy.corruptPrimaryNeedsQuarantine
        return emptyPlaylistLoadResult(allowEmptyMigrationWrite).copy(
            allowRoomPromotion = allowEmptyMigrationWrite || corruptPrimaryPreserved
        )
    }

    private fun emptyPlaylistLoadResult(allowMigrationWrite: Boolean): PlaylistLoadResult {
        val normalized = normalization.normalizePlaylistOrder(emptyList())
        return PlaylistLoadResult(
            playlists = normalized,
            migrationRequired = normalized.isNotEmpty(),
            allowMigrationWrite = allowMigrationWrite
        )
    }

    private fun recoverFromBackup(primaryWasCorrupt: Boolean): PlaylistLoadResult? {
        val backupText = readPlaylistBackupText()
        val backupParsed = backupText?.let { parsePlaylists(it, "backup") }
        if (backupText != null && backupParsed == null) {
            writePolicy.replaceBackup()
        }
        val primaryReadyForRestore = !primaryWasCorrupt || quarantineCorruptPrimaryForRestore()
        if (backupParsed == null) {
            return null
        }
        val repairSucceeded = primaryReadyForRestore && restorePlaylistBackup(backupText)
        NPLogger.w(
            "LocalPlaylistRepo",
            "Playlists recovered from backup: playlists=${backupParsed.normalized.size}, " +
                "songs=${backupParsed.normalized.sumOf { it.songs.size }}, primaryCorrupt=$primaryWasCorrupt, rewritten=$repairSucceeded"
        )
        return toLoadResult(backupParsed, allowMigrationWrite = repairSucceeded)
    }

    private fun readPlaylistBackupText(): String? {
        return runCatching(storage::readBackup)
            .onFailure { error -> NPLogger.e("LocalPlaylistRepo", "Failed to read playlist backup", error) }
            .getOrThrow()
    }

    private fun quarantineCorruptPrimaryForRestore(): Boolean {
        writePolicy.requirePrimaryQuarantine()
        return quarantineCorruptPrimary()
    }

    private fun restorePlaylistBackup(backupText: String): Boolean {
        return runCatching {
            storage.commit(backupText, rotateBackup = false)
        }.onFailure { error ->
            writePolicy.preserveBackup()
            NPLogger.e("LocalPlaylistRepo", "Failed to restore playlist backup", error)
        }.isSuccess
    }

    private fun quarantineCorruptPrimary(): Boolean {
        return runCatching(storage::quarantinePrimary)
            .onSuccess { quarantine ->
                writePolicy.finishPrimaryQuarantine()
                if (quarantine != null) {
                    NPLogger.w(
                        "LocalPlaylistRepo",
                        "Quarantined corrupt playlist storage: ${quarantine.name}"
                    )
                }
            }
            .onFailure { error ->
                writePolicy.preserveBackup()
                NPLogger.e("LocalPlaylistRepo", "Failed to quarantine corrupt playlists", error)
            }
            .isSuccess
    }

    private fun parsePlaylists(text: String, source: String): ParsedPlaylistCandidate? {
        return runCatching {
            validateLocalPlaylistJson(text, source)
            val type = object : TypeToken<List<LocalPlaylist>>() {}.type
            val decoded = requireNotNull(gson.fromJson<List<LocalPlaylist>>(text, type)) {
                "Playlist $source contains JSON null"
            }
            ParsedPlaylistCandidate(
                decoded = decoded,
                normalized = normalization.normalizePlaylistOrder(decoded)
            )
        }.onFailure { error ->
            NPLogger.e("LocalPlaylistRepo", "Failed to parse $source playlists", error)
        }.getOrNull()
    }

    fun parseFastPlaylistPreview(text: String, playlistId: Long): LocalPlaylist? {
        return runCatching {
            JsonReader(StringReader(text)).use { reader ->
                reader.beginArray()
                while (reader.hasNext()) {
                    if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                        reader.skipValue()
                        continue
                    }
                    reader.beginObject()
                    var candidateId: Long? = null
                    var targetObject: JsonObject? = null
                    val fieldsBeforeId = LinkedHashMap<String, com.google.gson.JsonElement>()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        if (name == "id" && reader.peek() == JsonToken.NUMBER) {
                            candidateId = reader.nextLong()
                            if (candidateId == playlistId) {
                                targetObject = JsonObject().apply {
                                    addProperty("id", candidateId)
                                    fieldsBeforeId.forEach { (key, value) -> add(key, value) }
                                }
                            } else {
                                fieldsBeforeId.clear()
                            }
                            continue
                        }
                        if (candidateId == playlistId) {
                            targetObject?.add(name, JsonParser.parseReader(reader))
                        } else if (candidateId == null) {
                            fieldsBeforeId[name] = JsonParser.parseReader(reader)
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endObject()
                    if (candidateId == playlistId && targetObject != null) {
                        val playlist = gson.fromJson(targetObject, LocalPlaylist::class.java)
                        return@use playlist.copy(
                            songs = playlist.songs
                                .filterNotNull()
                                .toMutableList()
                        )
                    }
                }
                reader.endArray()
                null
            }
        }.onFailure { error ->
            NPLogger.w(
                "LocalPlaylistRepo",
                "Failed to parse fast playlist preview: playlist=$playlistId",
                error
            )
        }.getOrNull()
    }

    fun persistToDisk(playlists: List<LocalPlaylist>, serialized: String = gson.toJson(playlists)) {
        if (writePolicy.corruptPrimaryNeedsQuarantine && !quarantineCorruptPrimary()) {
            throw IOException("Corrupt playlist storage could not be quarantined")
        }
        storage.commit(
            text = serialized,
            rotateBackup = !writePolicy.preserveBackupOnNextWrite,
            replaceBackupWithCommittedPrimary = writePolicy.replaceBackupOnNextWrite
        )
        writePolicy.finishLegacyWrite()
    }
}

private fun toLoadResult(
    candidate: ParsedPlaylistCandidate,
    allowMigrationWrite: Boolean
): PlaylistLoadResult {
    return PlaylistLoadResult(
        playlists = candidate.normalized,
        migrationRequired = candidate.normalized != candidate.decoded,
        allowMigrationWrite = allowMigrationWrite
    )
}
