package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.local.media.tags.coverExtensionForMimeType
import moe.ouom.neriplayer.data.local.media.tags.detectEditableCoverMimeType
import moe.ouom.neriplayer.data.local.media.tags.editableCoverPictureListsEquivalent
import moe.ouom.neriplayer.data.local.media.tags.editableMetadataSourceStableKey
import moe.ouom.neriplayer.data.local.media.tags.hasExpectedOneOfTagValues
import moe.ouom.neriplayer.data.local.media.tags.hasExpectedStandardLyrics
import moe.ouom.neriplayer.data.local.media.tags.hasExpectedTagValue
import moe.ouom.neriplayer.data.local.media.tags.normalizeEditableCoverMimeType
import moe.ouom.neriplayer.data.local.media.tags.propertyMapsEquivalent
import com.kyant.taglib.Picture
import com.kyant.taglib.PropertyMap
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMediaEditableTagReadbackTest {
    @Test
    fun `blank expected tag values require the tag to be absent or empty`() {
        val tags = propertyMap(
            "EMPTY" to emptyArray(),
            "TITLE" to arrayOf("Title")
        ).withNullEntry("UNSET")

        assertTrue(hasExpectedTagValue(tags, "MISSING", " "))
        assertTrue(hasExpectedTagValue(tags, "EMPTY", ""))
        assertTrue(hasExpectedTagValue(tags, "UNSET", "\t"))
        assertFalse(hasExpectedTagValue(tags, "TITLE", " "))
    }

    @Test
    fun `expected tag values match any trimmed stored value`() {
        val tags = propertyMap(
            "ARTIST" to arrayOf(" Other ", " Artist "),
            "ALBUM" to arrayOf("Album"),
            "EMPTY" to emptyArray()
        )

        assertTrue(hasExpectedTagValue(tags, "ARTIST", "Artist "))
        assertFalse(hasExpectedTagValue(tags, "ALBUM", "Another album"))
        assertFalse(hasExpectedTagValue(tags, "EMPTY", "Album"))
        assertFalse(hasExpectedTagValue(tags, "MISSING", "Album"))
    }

    @Test
    fun `cleared lyrics require every standard lyric tag to be empty`() {
        assertTrue(
            hasExpectedStandardLyrics(
                propertyMap("TITLE" to arrayOf("Title"), "UNSYNCEDLYRICS" to emptyArray()),
                audioExtension = "mp3",
                expectedLyrics = null
            )
        )
        assertTrue(
            hasExpectedStandardLyrics(
                propertyMap().withNullEntry("LYRICS"),
                audioExtension = "flac",
                expectedLyrics = " "
            )
        )
        assertFalse(
            hasExpectedStandardLyrics(
                propertyMap("UNSYNCEDLYRICS" to arrayOf("[00:01.00]left over")),
                audioExtension = "MP3",
                expectedLyrics = ""
            )
        )
    }

    @Test
    fun `written lyrics are accepted from any standard lyric tag of the container`() {
        val lyrics = "[00:01.00]line"

        assertTrue(
            hasExpectedStandardLyrics(
                propertyMap("DESCRIPTION" to arrayOf(" $lyrics ")),
                audioExtension = "m4a",
                expectedLyrics = lyrics
            )
        )
        assertFalse(
            hasExpectedStandardLyrics(
                propertyMap("DESCRIPTION" to arrayOf(lyrics)),
                audioExtension = "flac",
                expectedLyrics = lyrics
            )
        )
    }

    @Test
    fun `property maps are equivalent only with the same keys and values`() {
        val left = propertyMap("TITLE" to arrayOf("Title"), "ARTIST" to arrayOf("A", "B"))

        assertTrue(
            propertyMapsEquivalent(
                left,
                propertyMap("ARTIST" to arrayOf("A", "B"), "TITLE" to arrayOf("Title"))
            )
        )
        assertFalse(propertyMapsEquivalent(left, propertyMap("TITLE" to arrayOf("Title"))))
        assertFalse(
            propertyMapsEquivalent(
                left,
                propertyMap("TITLE" to arrayOf("Title"), "ARTIST" to arrayOf("B", "A"))
            )
        )
        assertFalse(
            propertyMapsEquivalent(
                left,
                propertyMap("TITLE" to arrayOf("Title"), "ALBUM" to arrayOf("A", "B"))
            )
        )
    }

    @Test
    fun `cover lists in role aware containers compare every picture field`() {
        val front = picture(byteArrayOf(1), description = "", type = "Front Cover", mime = "image/jpeg")

        assertTrue(
            editableCoverPictureListsEquivalent(
                arrayOf(front),
                arrayOf(picture(byteArrayOf(1), description = "", type = "front cover", mime = "IMAGE/JPEG")),
                audioExtension = "flac"
            )
        )
        assertFalse(
            editableCoverPictureListsEquivalent(
                arrayOf(front),
                arrayOf(picture(byteArrayOf(1), description = "cover", type = "Front Cover", mime = "image/jpeg")),
                audioExtension = "flac"
            )
        )
        assertFalse(
            editableCoverPictureListsEquivalent(
                arrayOf(front),
                arrayOf(picture(byteArrayOf(1), description = "", type = "Back Cover", mime = "image/jpeg")),
                audioExtension = "mp3"
            )
        )
        assertFalse(
            editableCoverPictureListsEquivalent(
                arrayOf(front),
                arrayOf(picture(byteArrayOf(1), description = "", type = "Front Cover", mime = "image/png")),
                audioExtension = "mp3"
            )
        )
    }

    @Test
    fun `cover lists in roleless containers compare only image bytes`() {
        val stored = picture(byteArrayOf(1, 2), description = "", type = "Other", mime = "image/png")
        val written = picture(byteArrayOf(1, 2), description = "cover", type = "Front Cover", mime = "image/jpeg")

        assertTrue(editableCoverPictureListsEquivalent(arrayOf(stored), arrayOf(written), " M4A "))
        assertFalse(
            editableCoverPictureListsEquivalent(
                arrayOf(stored),
                arrayOf(picture(byteArrayOf(3), description = "", type = "Other", mime = "image/png")),
                "mp4"
            )
        )
        assertFalse(
            editableCoverPictureListsEquivalent(arrayOf(stored), arrayOf(stored, written), "mp4")
        )
    }

    @Test
    fun `editable metadata keeps an explicit source stable key`() {
        val song = song(sourceStableKey = "  local:abc  ")

        assertEquals("local:abc", editableMetadataSourceStableKey(song))
    }

    @Test
    fun `editable metadata falls back to the song identity without a source key`() {
        listOf(null, "   ").forEach { sourceKey ->
            val song = song(sourceStableKey = sourceKey)

            assertEquals(song.stableKey(), editableMetadataSourceStableKey(song))
        }
    }

    @Test
    fun `cover mime aliases normalize to canonical types and extensions`() {
        assertEquals("image/jpeg", normalizeEditableCoverMimeType("IMAGE/JPG"))
        assertEquals("image/jpeg", normalizeEditableCoverMimeType("image/pjpeg"))
        assertEquals("image/bmp", normalizeEditableCoverMimeType("image/x-ms-bmp"))
        assertEquals("image/webp", normalizeEditableCoverMimeType("Image/WebP"))

        assertEquals("png", coverExtensionForMimeType("image/PNG"))
        assertEquals("webp", coverExtensionForMimeType("image/webp"))
        assertEquals("gif", coverExtensionForMimeType("image/gif"))
        assertEquals("bmp", coverExtensionForMimeType("image/x-ms-bmp"))
        assertEquals("jpg", coverExtensionForMimeType("image/pjpeg"))
        assertEquals("jpg", coverExtensionForMimeType("image/heic"))
    }

    @Test
    fun `one of several tag keys may carry the expected value`() {
        val tags = propertyMap("ALBUMARTIST" to arrayOf(" Band "), "EMPTY" to emptyArray())
        val keys = listOf("ALBUM ARTIST", "ALBUMARTIST")

        assertTrue(hasExpectedOneOfTagValues(tags, keys, "Band "))
        assertFalse(hasExpectedOneOfTagValues(tags, keys, "Other"))
        assertFalse(hasExpectedOneOfTagValues(tags, keys, " "))
        assertTrue(hasExpectedOneOfTagValues(tags, listOf("EMPTY", "MISSING"), "\t"))
    }

    @Test
    fun `an unspecified tag value is only checked for absence on request`() {
        val tags = propertyMap("COMMENT" to arrayOf("kept")).withNullEntry("UNSET")

        assertTrue(hasExpectedOneOfTagValues(tags, listOf("COMMENT"), null))
        assertFalse(hasExpectedOneOfTagValues(tags, listOf("COMMENT"), null, verifyMissing = true))
        assertTrue(hasExpectedOneOfTagValues(tags, listOf("UNSET", "MISSING"), null, verifyMissing = true))
    }

    @Test
    fun `cover bytes are identified by their magic numbers`() {
        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        fun ascii(value: String, size: Int = value.length) = value.toByteArray(Charsets.US_ASCII).copyOf(size)
        val webp = ascii("RIFF", 12).also { "WEBP".toByteArray(Charsets.US_ASCII).copyInto(it, 8) }

        assertEquals("image/jpeg", detectEditableCoverMimeType(bytes(0xFF, 0xD8, 0xFF)))
        assertEquals("image/png", detectEditableCoverMimeType(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals("image/gif", detectEditableCoverMimeType(ascii("GIF87a")))
        assertEquals("image/gif", detectEditableCoverMimeType(ascii("GIF89a")))
        assertEquals("image/bmp", detectEditableCoverMimeType(ascii("BM")))
        assertEquals("image/webp", detectEditableCoverMimeType(webp))
    }

    @Test
    fun `truncated or unknown cover bytes have no detected type`() {
        val riffWave = "RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(Charsets.US_ASCII)

        assertNull(detectEditableCoverMimeType(ByteArray(0)))
        assertNull(detectEditableCoverMimeType(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertNull(detectEditableCoverMimeType(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertNull(detectEditableCoverMimeType("GIF88a".toByteArray(Charsets.US_ASCII)))
        assertNull(detectEditableCoverMimeType(riffWave))
    }

    private fun propertyMap(vararg entries: Pair<String, Array<String>>): PropertyMap = hashMapOf(*entries)

    // TagLib 通过 JNI 构造 HashMap, 键存在但值为 null 时也应视为未写入
    @Suppress("UNCHECKED_CAST")
    private fun PropertyMap.withNullEntry(key: String): PropertyMap = apply {
        (this as HashMap<String, Array<String>?>)[key] = null
    }

    private fun picture(data: ByteArray, description: String, type: String, mime: String) = Picture(
        data = data,
        description = description,
        pictureType = type,
        mimeType = mime
    )

    private fun song(sourceStableKey: String?) = SongItem(
        id = 42L,
        name = "Title",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 1_000L,
        coverUrl = null,
        mediaUri = "content://media/external/audio/media/42",
        sourceStableKey = sourceStableKey
    )
}
