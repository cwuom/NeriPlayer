package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.local.refresh.LocalLibraryFileState.MISSING
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryFileState.PRESENT
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryFileState.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LocalLibraryFileProbeTest {
    private val storage = FakeLibraryStorage()
    private val probe = LocalLibraryFileProbe(storage, knownVolumes = setOf("external_primary"))
    private val song = fileSong("$MUSIC/a.mp3", mediaUri = mediaStoreUri(1))
    private val pathOnly = fileSong("$MUSIC/a.mp3")
    private val contentOnly = fileSong(path = null, mediaUri = mediaStoreUri(1))

    @Test
    fun `an existing file is present`() {
        storage.existingPaths += "$MUSIC/a.mp3"

        assertEquals(PRESENT, probe.stateOf(song))
        assertEquals(PRESENT, probe.stateOf(pathOnly))
    }

    @Test
    fun `a file gone from disk and from the media store is missing`() {
        assertEquals(MISSING, probe.stateOf(song))
        assertEquals(MISSING, probe.stateOf(pathOnly))
    }

    @Test
    fun `a file that still opens is present wherever it moved`() {
        storage.contents[mediaStoreUri(1)] = PRESENT

        assertEquals(PRESENT, probe.stateOf(song))
        assertEquals(PRESENT, probe.stateOf(contentOnly))
    }

    @Test
    fun `a lost grant does not hide that the path is gone`() {
        storage.contents[mediaStoreUri(1)] = UNKNOWN

        assertEquals(MISSING, probe.stateOf(song))
        assertEquals(UNKNOWN, probe.stateOf(contentOnly))
    }

    @Test
    fun `nothing is missing without the audio permission`() {
        storage.audioReadable = false

        assertEquals(UNKNOWN, probe.stateOf(song))
        assertEquals(UNKNOWN, probe.stateOf(pathOnly))
        assertEquals(UNKNOWN, probe.stateOf(contentOnly))
    }

    @Test
    fun `nothing is missing while its volume is unplugged`() {
        storage.unmountedRoots += "/storage/emulated/0"
        storage.volumes.clear()

        assertEquals(UNKNOWN, probe.stateOf(song))
        assertEquals(UNKNOWN, probe.stateOf(contentOnly))
    }

    @Test
    fun `folders of other apps are never judged`() {
        val path = "/storage/emulated/0/Android/data/other.app/a.mp3"

        assertEquals(UNKNOWN, probe.stateOf(fileSong(path)))
        assertEquals(UNKNOWN, probe.stateOf(fileSong(path, mediaUri = mediaStoreUri(2))))
    }

    @Test
    fun `the app's own copies need no permission to be judged`() {
        storage.audioReadable = false
        storage.privateRoots += "/data/user/0/app/files"

        assertEquals(MISSING, probe.stateOf(fileSong("/data/user/0/app/files/Imports/a.mp3")))
    }

    @Test
    fun `the app's own folder on a removed card is not judged`() {
        val path = "/storage/1A2B-3C4D/Android/data/app/files/Music/a.mp3"
        storage.privateRoots += "/storage/1A2B-3C4D/Android/data/app"
        storage.unmountedRoots += "/storage/1A2B-3C4D"

        assertEquals(UNKNOWN, probe.stateOf(fileSong(path)))

        storage.unmountedRoots.clear()
        assertEquals(MISSING, probe.stateOf(fileSong(path)))
    }

    @Test
    fun `a song is readable when its path or its content opens`() {
        storage.existingPaths += "$MUSIC/a.mp3"
        assertTrue(probe.isReadable(pathOnly))

        storage.lockedPaths += "$MUSIC/a.mp3"
        assertFalse(probe.isReadable(pathOnly))
        assertFalse(probe.isReadable(song))

        storage.contents[mediaStoreUri(1)] = PRESENT
        assertTrue(probe.isReadable(song))
        assertTrue(probe.isReadable(contentOnly))
    }

    @Test
    fun `a path worked out from a document address does not make it readable`() {
        val document = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fa.mp3"
        val song = fileSong(path = null, mediaUri = document)
        storage.existingPaths += "$MUSIC/a.mp3"
        assertFalse(probe.isReadable(song))

        storage.contents[document] = PRESENT
        assertTrue(probe.isReadable(song))
    }

    @Test
    fun `a single picked document answers while its own grant lasts`() {
        val document = "content://com.android.externalstorage.documents/document/1A2B-3C4D%3Aa.mp3"
        storage.audioReadable = false
        assertEquals(UNKNOWN, probe.stateOf(fileSong(path = null, mediaUri = document)))

        storage.readableTrees += document
        assertEquals(MISSING, probe.stateOf(fileSong(path = null, mediaUri = document)))
    }

    @Test
    fun `android 10 relies on the provider instead of the path`() {
        storage.pathsTrusted = false

        assertEquals(UNKNOWN, probe.stateOf(pathOnly))
        assertEquals(MISSING, probe.stateOf(song))
        assertEquals(MISSING, probe.stateOf(contentOnly))
    }

    @Test
    fun `a granted folder answers for its documents without the audio permission`() {
        storage.audioReadable = false
        val document = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A/document/1A2B-3C4D%3Aa.mp3"

        assertEquals(UNKNOWN, probe.stateOf(fileSong(path = null, mediaUri = document)))
        storage.readableTrees += "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"
        assertEquals(MISSING, probe.stateOf(fileSong(path = null, mediaUri = document)))
        storage.contents[document] = UNKNOWN
        assertEquals(UNKNOWN, probe.stateOf(fileSong(path = null, mediaUri = document)))
    }

    @Test
    fun `other providers and songs without an address are never judged`() {
        assertEquals(UNKNOWN, probe.stateOf(fileSong(path = null, mediaUri = "content://cloud.example/document/9")))
        assertEquals(UNKNOWN, probe.stateOf(fileSong(path = null, mediaUri = null)))
    }

    @Test
    fun `a media store row is only missing when every known volume is mounted`() {
        val withCard = LocalLibraryFileProbe(storage, knownVolumes = setOf("external_primary", "1a2b-3c4d"))
        val withoutRecord = LocalLibraryFileProbe(storage, knownVolumes = emptySet())

        assertEquals(UNKNOWN, withCard.stateOf(contentOnly))
        assertEquals(UNKNOWN, withoutRecord.stateOf(contentOnly))
        storage.volumes += "1a2b-3c4d"
        assertEquals(MISSING, withCard.stateOf(contentOnly))
    }
}
