@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.MediaSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class OwnedMediaSourceFactoryTest {
    private val opened = ArrayList<String>()
    private val upstream = DataSource.Factory { Recording() }
    private var used: DataSource.Factory? = null
    private val source = mock(MediaSource::class.java)
    private val factory = OwnedMediaSourceFactory(upstream) { dataSources ->
        mock(MediaSource.Factory::class.java).also { inner ->
            `when`(inner.createMediaSource(any() ?: MediaItem.EMPTY)).thenAnswer { source.also { used = dataSources } }
        }
    }

    private inner class Recording : DataSource {
        override fun open(dataSpec: DataSpec): Long = C.LENGTH_UNSET.toLong().also { opened += dataSpec.uri.toString() }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() = Unit
        override fun addTransferListener(transferListener: TransferListener) = Unit
    }

    private fun request(vararg urls: String): List<String> {
        opened.clear()
        urls.forEach { checkNotNull(used).createDataSource().open(DataSpec(Uri.parse(it))) }
        return opened.toList()
    }

    @Test
    fun everyRequestOfAPlaylistCarriesItsOwner() {
        assertSame(source, factory.createMediaSource(MediaItem.fromUri("https://a.example/live.m3u8?k=1#neri-mod-list=com.example.a")))
        assertEquals(
            listOf(
                "https://a.example/live.m3u8?k=1#neri-mod-list=com.example.a",
                "http://192.168.1.1/1.ts#neri-mod-list=com.example.a",
                "https://b.example/key?x=1#neri-mod-list=com.example.a",
                "data:text/plain,a"
            ),
            request(
                "https://a.example/live.m3u8?k=1#neri-mod-list=com.example.a", "http://192.168.1.1/1.ts",
                "https://b.example/key?x=1#neri-mod-list=com.example.other", "data:text/plain,a"
            )
        )
    }

    @Test
    fun ordinarySongsAreLeftAlone() {
        factory.createMediaSource(MediaItem.fromUri("https://a.example/a.mp3"))
        assertSame(upstream, used)
    }

    /** 模组那边靠路径和类型猜哪些是播放列表，播放器认得的必须都在里面 */
    @Test
    fun playlistsAreRecognisedByPathOrTypeOnly() {
        fun isPlaylist(url: String, type: String? = null) =
            Util.inferContentTypeForUriAndMimeType(Uri.parse(url), type) == C.CONTENT_TYPE_HLS
        val recognised = listOf(
            "https://a.example/live.M3U8", "https://a.example/live.%6D3u8", "https://a.example/a.ism/manifest(format=m3u8-aapl)"
        )
        assertEquals(recognised.map { true }, recognised.map { isPlaylist(it) })
        assertEquals(true, isPlaylist("https://a.example/live", "application/x-mpegURL"))
        val others = listOf("https://a.example/live?f=.m3u8", "https://a.example/live.m3u", "https://m3u8.example/live")
        assertEquals(others.map { false }, others.map { isPlaylist(it) })
    }
}
