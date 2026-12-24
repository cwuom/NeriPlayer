package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.media.tags.ContainerMetadata
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.naming.ParsedManagedDownloadFileName
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LocalAudioImportGuessedIdentityTest {
    private val context = mock(Context::class.java)
    private val previousMediaAccess = LocalMediaHostAccess.replaceForTest(null)
    private val tagReads = AtomicInteger()

    @Before
    fun bindMediaHost() {
        val downloads = mock(LocalMediaDownloadAccess::class.java)
        doReturn(listOf(ARTIST_FIRST)).`when`(downloads).candidateFileNameTemplates(isNull())
        doReturn(ParsedManagedDownloadFileName(title = "G.E.M.邓紫棋", artist = "倒数"))
            .`when`(downloads).parseBaseName("倒数 - G.E.M.邓紫棋", ARTIST_FIRST)
        LocalMediaHostAccess.bind(downloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })
    }

    @After
    fun restoreMediaHost() {
        LocalMediaHostAccess.replaceForTest(previousMediaAccess)
    }

    @Test
    fun `importing a song before its tags were read puts title and artist the right way round`() {
        val hydrated = hydrate(guessed, ContainerMetadata("倒数", "G.E.M.邓紫棋", "另一个童话"))

        assertEquals("倒数", hydrated.name)
        assertEquals("G.E.M.邓紫棋", hydrated.artist)
        assertEquals("另一个童话", hydrated.album)
        assertEquals("倒数", hydrated.originalName)
        assertEquals("G.E.M.邓紫棋", hydrated.originalArtist)
        assertEquals(1, tagReads.get())
    }

    @Test
    fun `songs without readable tags keep the guess from the file name`() {
        assertEquals(guessed, hydrate(guessed, null))
        assertEquals(guessed, hydrate(guessed, ContainerMetadata()))
    }

    @Test
    fun `songs whose tags are already known are not opened again`() {
        val tagged = guessed.copy(name = "倒数", artist = "G.E.M.邓紫棋", album = "另一个童话")

        assertSame(tagged, hydrate(tagged, ContainerMetadata("wrong", "wrong", "wrong")))
        assertEquals(0, tagReads.get())
    }

    @Test
    fun `an identity counts as guessed only while every field comes from the file name`() {
        val plain = guessed.copy(localFileName = "track01.flac", name = "track01", artist = "未知艺术家")

        assertTrue(isIdentityGuessedFromFileName(guessed))
        assertTrue(isIdentityGuessedFromFileName(plain))
        assertTrue(isIdentityGuessedFromFileName(plain.copy(album = "")))
        assertFalse(isIdentityGuessedFromFileName(plain.copy(name = "倒数")))
        assertFalse(isIdentityGuessedFromFileName(plain.copy(artist = "G.E.M.邓紫棋")))
        assertFalse(isIdentityGuessedFromFileName(guessed.copy(album = "另一个童话")))
        assertFalse(isIdentityGuessedFromFileName(guessed.copy(localFileName = null, mediaUri = null)))
    }

    private fun hydrate(song: SongItem, tags: ContainerMetadata?): SongItem =
        hydrateScannedSongRawIdentity(context, song) { _, _ ->
            tagReads.incrementAndGet()
            tags
        }

    private val guessed = SongItem(
        id = 1L,
        name = "G.E.M.邓紫棋",
        artist = "倒数",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        albumId = 0L,
        durationMs = 229_000L,
        coverUrl = null,
        mediaUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2F1",
        originalName = "G.E.M.邓紫棋",
        originalArtist = "倒数",
        localFileName = "倒数 - G.E.M.邓紫棋.flac",
        channelId = "local"
    )

    private companion object {
        const val ARTIST_FIRST = "%artist% - %title%"
    }
}
