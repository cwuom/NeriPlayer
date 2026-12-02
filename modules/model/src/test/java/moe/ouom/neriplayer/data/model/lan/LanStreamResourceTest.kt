package moe.ouom.neriplayer.data.model.lan

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class LanStreamResourceTest {
    private val id = "12345678-1234-1234-1234-123456789abc"
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun completeIdentityProvidesTheExactVerifiedDownloadResource() {
        val stream = LanStreamResource(id, "audio/mpeg", 3, sha256 = hash)
        assertEquals(LanFileResource(id, hash, 3, "audio/mpeg"), stream.completeFile())
        val decoded = Json.decodeFromString<LanStreamResource>(Json.encodeToString(stream))
        assertEquals(stream.completeFile(), decoded.completeFile())
    }

    @Test fun incompleteAndMalformedIdentitiesCannotStartCompleteAudioDownloads() {
        val complete = LanStreamResource(id, "audio/mpeg", 3, sha256 = hash)
        for (invalid in listOf(
            complete.copy(sha256 = null), complete.copy(sha256 = "invalid"),
            complete.copy(sha256 = hash.uppercase()), complete.copy(byteLength = null),
            complete.copy(byteLength = 0), complete.copy(byteLength = 1024L * 1024 * 1024 + 1),
            complete.copy(mediaId = "invalid"), complete.copy(mimeType = "text/html")
        )) assertNull(invalid.toString(), invalid.completeFile())
        assertFalse(complete.copy(sha256 = "invalid").valid())
    }

    @Test fun oldStreamDescriptorsStillDecodeButHaveNoCompleteFileIdentity() {
        val old = Json.decodeFromString<LanStreamResource>(
            """{"mediaId":"$id","mimeType":"audio/mpeg","byteLength":3}"""
        )
        assertTrue(old.valid())
        assertNull(old.completeFile())
    }
}
