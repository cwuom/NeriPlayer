package moe.ouom.neriplayer.core.download.storage

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.core.download.PendingDownloadQueueEntry
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.WorkingResumeFingerprint

class ManagedDownloadStorageJsonCodecTest {
    @Test
    fun `subtitle survives download queue persistence and resume with legacy metadata still readable`() {
        val song = SongItem(7L, "Song", "Artist", "Album", 0L, 0L, null, channelId = "netease", subtitle = "译名")
        val codec = ManagedDownloadStorageJsonCodec
        val entry = PendingDownloadQueueEntry("key", song, order = 0, queuedAtMs = 10L)
        val queue = codec.serializePendingDownloadQueuePayload(listOf(entry), updatedAtMs = 11L)
        assertEquals("译名", codec.parsePendingDownloadQueuePayload(queue).single().song.subtitle)
        val resume = codec.workingResumeMetadataToJson(song)
        assertEquals("译名", codec.workingResumeMetadataSongFromJson(resume.toString())?.subtitle)
        resume.remove("subtitle")
        assertEquals(null, requireNotNull(codec.workingResumeMetadataSongFromJson(resume.toString())).subtitle)
    }

    @Test
    fun `queued and interrupted downloads retain the content label and tolerate old and future metadata`() {
        val song = SongItem(
            7L, "Song", "Artist", "Album", 0L, 0L, null,
            mediaUri = "ytmusic://video/example", channelId = "youtubeMusic", youtubeContentLabel = YouTubeContentLabel.MUSIC_VIDEO
        )
        val codec = ManagedDownloadStorageJsonCodec
        val pending = PendingDownloadQueueEntry("key", song, order = 0, queuedAtMs = 10L)
        val queue = codec.serializePendingDownloadQueuePayload(listOf(pending), updatedAtMs = 11L)
        assertEquals(song.youtubeContentLabel, codec.parsePendingDownloadQueuePayload(queue).single().song.youtubeContentLabel)
        val resume = codec.workingResumeMetadataToJson(song)
        assertEquals(song.youtubeContentLabel, codec.workingResumeMetadataSongFromJson(resume.toString())?.youtubeContentLabel)
        resume.put("youtubeContentLabel", "FUTURE_LABEL")
        assertEquals(null, requireNotNull(codec.workingResumeMetadataSongFromJson(resume.toString())).youtubeContentLabel)
        resume.remove("youtubeContentLabel")
        assertEquals(null, requireNotNull(codec.workingResumeMetadataSongFromJson(resume.toString())).youtubeContentLabel)
    }


    @Test
    fun `stored entries skip non objects and entries without a name or reference`() {
        val entry = StoredEntry(
            name = "Song.flac",
            reference = "content://tree/song",
            mediaUri = "content://media/song",
            localFilePath = null,
            sizeBytes = 42L,
            lastModifiedMs = 7L
        )
        val array = ManagedDownloadStorageJsonCodec.storedEntriesToJsonArray(listOf(entry))
            .put("not an object")
            .put(JSONObject().put("name", "Orphan.flac"))
            .put(JSONObject().put("reference", "content://tree/nameless"))

        assertEquals(listOf(entry), ManagedDownloadStorageJsonCodec.storedEntriesFromJsonArray(array))
        assertEquals(
            emptyList<StoredEntry>(),
            ManagedDownloadStorageJsonCodec.storedEntriesFromJsonArray(null)
        )
    }

    @Test
    fun `fingerprint merge preserves other fields and replaces the previous fingerprint`() {
        val raw = JSONObject()
            .put("operationId", "op-1")
            .put("resumeFingerprint", JSONObject().put("etag", "\"old\""))
            .toString()

        val merged = ManagedDownloadStorageJsonCodec.mergeWorkingResumeFingerprint(
            raw,
            WorkingResumeFingerprint(etag = "\"new\"", expectedContentLength = 0L)
        )

        assertEquals("op-1", merged.getString("operationId"))
        assertEquals("\"new\"", merged.getJSONObject("resumeFingerprint").getString("etag"))
        assertFalse(merged.getJSONObject("resumeFingerprint").has("expectedContentLength"))
        assertFalse(merged.getJSONObject("resumeFingerprint").has("contentId"))
        val named = WorkingResumeFingerprint(sourceUrl = "https://a", contentId = "mod:a.b:f1")
        val stored = ManagedDownloadStorageJsonCodec.mergeWorkingResumeFingerprint(null, named).toString()
        assertEquals(named, ManagedDownloadStorageJsonCodec.workingResumeFingerprintFromJson(stored))
        assertEquals(
            WorkingResumeFingerprint(etag = "\"new\""),
            ManagedDownloadStorageJsonCodec.workingResumeFingerprintFromJson(merged.toString())
        )
    }

    @Test
    fun `fingerprint merge drops empty fingerprints and recovers from unreadable metadata`() {
        val raw = JSONObject()
            .put("operationId", "op-1")
            .put("resumeFingerprint", JSONObject().put("etag", "\"old\""))
            .toString()

        val cleared = ManagedDownloadStorageJsonCodec.mergeWorkingResumeFingerprint(raw, null)
        assertEquals("op-1", cleared.getString("operationId"))
        assertFalse(cleared.has("resumeFingerprint"))

        val emptyFingerprint = ManagedDownloadStorageJsonCodec.mergeWorkingResumeFingerprint(
            raw,
            WorkingResumeFingerprint(sourceUrl = " ", expectedContentLength = -1L)
        )
        assertFalse(emptyFingerprint.has("resumeFingerprint"))

        val fingerprint = WorkingResumeFingerprint(sourceUrl = "https://example.com/a")
        listOf(null, "  ", "{broken").forEach { unreadable ->
            val rebuilt = ManagedDownloadStorageJsonCodec.mergeWorkingResumeFingerprint(unreadable, fingerprint)
            assertEquals(listOf("resumeFingerprint"), rebuilt.keys().asSequence().toList())
            assertEquals("https://example.com/a", rebuilt.getJSONObject("resumeFingerprint").getString("sourceUrl"))
        }
    }

    @Test
    fun `cancelled keys ignore blank and null entries`() {
        assertEquals(emptySet<String>(), ManagedDownloadStorageJsonCodec.parseCancelledDownloadKeysPayload("{}"))

        val raw = JSONObject()
            .put("keys", JSONArray().put("b").put(" ").put(JSONObject.NULL).put("a"))
            .toString()
        assertEquals(setOf("a", "b"), ManagedDownloadStorageJsonCodec.parseCancelledDownloadKeysPayload(raw))

        val serialized = ManagedDownloadStorageJsonCodec.serializeCancelledDownloadKeysPayload(
            setOf("z", "", "m"),
            updatedAtMs = 9L
        )
        assertEquals(listOf("m", "z"), JSONObject(serialized).getJSONArray("keys").let { keys ->
            (0 until keys.length()).map(keys::getString)
        })
        assertEquals(setOf("m", "z"), ManagedDownloadStorageJsonCodec.parseCancelledDownloadKeysPayload(serialized))
    }

    @Test
    fun `working resume song keeps only identifiable named netease artists`() {
        val raw = JSONObject()
            .put("id", 7L)
            .put("name", "Song")
            .put(
                "neteaseArtists",
                JSONArray()
                    .put(JSONObject().put("id", 1L).put("name", "First"))
                    .put("not an object")
                    .put(JSONObject().put("name", "No id"))
                    .put(JSONObject().put("id", 3L).put("name", " "))
                    .put(JSONObject().put("id", 4L).put("name", "Second"))
            )
            .toString()

        val song = ManagedDownloadStorageJsonCodec.workingResumeMetadataSongFromJson(raw)

        assertEquals(
            listOf(NeteaseArtistSummary(id = 1L, name = "First"), NeteaseArtistSummary(id = 4L, name = "Second")),
            song?.neteaseArtists
        )
        val withoutArtists = ManagedDownloadStorageJsonCodec.workingResumeMetadataSongFromJson(
            JSONObject().put("id", 8L).put("name", "Other").toString()
        )
        assertTrue(withoutArtists?.neteaseArtists.orEmpty().isEmpty())
        assertEquals("Other", withoutArtists?.name)
    }
}
