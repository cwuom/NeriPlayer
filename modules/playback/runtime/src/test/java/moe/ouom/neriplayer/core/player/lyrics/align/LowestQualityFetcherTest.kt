@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lyrics.align

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.data.model.SongItem
import okhttp3.Call
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LowestQualityFetcherTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val song = SongItem(1L, "song", "artist", "album", 1L, 60_000L, null)
    private val directory by lazy { File(folder.root, "audio") }
    private val requests = ArrayList<String>()
    private var urls = listOf("https://cdn.test/a", "https://cdn.test/b")
    private var ready = true
    private var unmetered = true
    private var respond: (String) -> DataSource = { FakeSource(AUDIO) }

    private val fetcher by lazy {
        LowestQualityFetcher(directory, mock(Call.Factory::class.java), { unmetered }, { _, key -> urls.also { requests += key } }) {
            if (ready) DataSource.Factory { LoggedSource() } else null
        }
    }

    @Test
    fun `the first address that works is kept until it has been listened to`() = runBlocking<Unit> {
        val fetched = checkNotNull(fetcher.fetch(song, KEY))

        val file = File((fetched.audio as TrackAudio.Local).uri)
        assertArrayEquals(AUDIO, file.readBytes())
        assertEquals(listOf(KEY, "https://cdn.test/a"), requests)
        fetched.close()
        assertFalse(file.exists())
    }

    @Test
    fun `a broken address falls back to the next one`() = runBlocking<Unit> {
        respond = { url -> FakeSource(AUDIO, failAt = if (url.endsWith("a")) 2 else Int.MAX_VALUE) }

        val fetched = checkNotNull(fetcher.fetch(song, KEY))

        assertArrayEquals(AUDIO, File((fetched.audio as TrackAudio.Local).uri).readBytes())
        assertEquals(listOf(KEY, "https://cdn.test/a", "https://cdn.test/b"), requests)
    }

    @Test
    fun `nothing is left behind when no address works`() = runBlocking<Unit> {
        respond = { url -> FakeSource(if (url.endsWith("a")) ByteArray(0) else AUDIO, failAt = 2) }

        assertNull(fetcher.fetch(song, KEY))
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `a song without an address or a player is not fetched`() = runBlocking<Unit> {
        urls = emptyList()
        assertNull(fetcher.fetch(song, KEY))

        urls = listOf("https://cdn.test/a")
        ready = false
        assertNull(fetcher.fetch(song, KEY))
    }

    @Test
    fun `an error while looking up the address is not passed on`() = runBlocking<Unit> {
        val failing = LowestQualityFetcher(directory, mock(Call.Factory::class.java), { true }, { _, _ -> error("offline") }) { null }

        assertNull(failing.fetch(song, KEY))
    }

    @Test
    fun `a song that is too long to listen to is never requested`() = runBlocking<Unit> {
        assertNull(fetcher.fetch(song.copy(durationMs = 3_600_000L), KEY))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `nothing is requested on a metered network`() = runBlocking<Unit> {
        unmetered = false

        assertNull(fetcher.fetch(song, KEY))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a caller can be stricter about the network, also during the download`() = runBlocking<Unit> {
        assertNull(fetcher.fetch(song, KEY) { false })
        assertTrue(requests.isEmpty())

        var reads = 0
        var wifi = true
        respond = { FakeSource(AUDIO, onRead = { if (++reads == 2) wifi = false }) }
        assertNull(fetcher.fetch(song, KEY) { wifi })
        assertEquals(2, reads)
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `half a song is not kept when the network becomes metered`() = runBlocking<Unit> {
        var reads = 0
        respond = { FakeSource(AUDIO, onRead = { if (++reads == 2) unmetered = false }) }

        assertNull(fetcher.fetch(song, KEY))
        assertEquals(2, reads)
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `leftovers of an earlier run are cleared`() = runBlocking<Unit> {
        directory.mkdirs()
        File(directory, "old").writeText("old")

        fetcher.fetch(song, KEY)

        assertEquals(listOf("song1"), directory.list()?.toList())
    }

    @Test
    fun `several songs can be fetched without touching each other`() = runBlocking<Unit> {
        val first = checkNotNull(fetcher.fetch(song, KEY))
        val second = checkNotNull(fetcher.fetch(song.copy(id = 2L), KEY))

        second.close()
        assertArrayEquals(AUDIO, File((first.audio as TrackAudio.Local).uri).readBytes())
        first.close()
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `leaving stops the download and deletes the file`() = runBlocking<Unit> {
        val reading = CountDownLatch(1)
        respond = { FakeSource(AUDIO, onRead = { reading.countDown(); Thread.sleep(10_000) }) }
        val job = launch(Dispatchers.IO) { fetcher.fetch(song, KEY) }
        assertTrue(withContext(Dispatchers.IO) { reading.await(5, TimeUnit.SECONDS) })

        withTimeout(5_000) { job.cancelAndJoin() }

        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    /** 打开时才知道地址，再交给 [respond] 给出的内容 */
    private inner class LoggedSource : DataSource {
        private var delegate: DataSource? = null

        override fun open(dataSpec: DataSpec): Long {
            requests += dataSpec.uri.toString()
            return respond(dataSpec.uri.toString()).also { delegate = it }.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int) = checkNotNull(delegate).read(buffer, offset, length)
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun getUri(): Uri? = delegate?.uri
        override fun close() = Unit
    }

    private class FakeSource(
        private val bytes: ByteArray,
        private val failAt: Int = Int.MAX_VALUE,
        private val onRead: () -> Unit = {}
    ) : DataSource {
        private var position = 0

        override fun open(dataSpec: DataSpec): Long = bytes.size.toLong()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            onRead()
            if (position >= failAt) throw IOException("connection reset")
            if (position == bytes.size) return C.RESULT_END_OF_INPUT
            buffer[offset] = bytes[position++]
            return 1
        }

        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }

    private companion object {
        const val KEY = "netease-1-exhigh"
        val AUDIO = byteArrayOf(1, 2, 3, 4)
    }
}
