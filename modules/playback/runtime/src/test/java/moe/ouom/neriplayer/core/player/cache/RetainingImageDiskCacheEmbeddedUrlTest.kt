@file:OptIn(coil.annotation.ExperimentalCoilApi::class)

package moe.ouom.neriplayer.core.player.cache

import coil.ImageLoader
import coil.disk.DiskCache
import java.io.File
import kotlinx.coroutines.test.runTest
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class RetainingImageDiskCacheEmbeddedUrlTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val url = "https://p1.music.126.net/a.jpg"

    @Test
    fun `surface specific keys read the cover bytes stored under the remote URL`() {
        val delegate = realCache()
        write(delegate, url)
        val disk = track(delegate)
        val keys = listOf(
            "nowplaying-blur:$url:1.5:v",
            "nowplaying-blur:$url:null:revision:song-key:$url",
            "nowplaying-cover|$url|1|2|3|data=$url",
            "nowplaying-cover|$url|1|2|3",
            "netease:42|data=$url",
            "playlist-row-cover|song|generation=1|cover=/storage/emulated/0/a.jpg|$url"
        )

        for (key in keys) {
            val snapshot = disk.openSnapshot(key)
            assertTrue(key, snapshot != null)
            requireNotNull(snapshot).use {
                val data = disk.fileSystem.source(it.data).buffer().use { source -> source.readUtf8() }
                assertEquals(key, "data:$url", data)
            }
            assertNull("回退读取不能在组合键下另存一份 $key", delegate.openSnapshot(key))
        }
        assertEquals(setOf(url), disk.knownKeys())
    }

    @Test
    fun `an existing surface entry still takes precedence over the remote URL`() {
        val delegate = realCache()
        val key = "netease:42|data=$url"
        write(delegate, url)
        write(delegate, key)
        val disk = track(delegate)

        requireNotNull(disk.openSnapshot(key)).use {
            assertEquals("data:$key", disk.fileSystem.source(it.data).buffer().use { source -> source.readUtf8() })
        }
    }

    @Test
    fun `local and content covers never fall back to a URL entry`() {
        val delegate = realCache()
        val local = "/storage/emulated/0/Music/a.jpg"
        val content = "content://media/external/images/media/1"
        listOf(local, content, url).forEach { write(delegate, it) }
        val disk = track(delegate)

        listOf(
            "nowplaying-cover|$content|1|2|3|data=$content",
            "nowplaying-cover|$local|1|2|3|data=$local",
            "nowplaying-blur:$content:1.5:v",
            "netease:42|data=$local",
            "playlist-row-cover|song|$content",
            "unrelated:$url",
            "netease:42|data=${url}b"
        ).forEach { key -> assertNull(key, disk.openSnapshot(key)) }
    }

    @Test
    fun `embedded URL extraction is the exact inverse of cover key matching`() {
        assertEquals(url, embeddedRemoteCoverUrl("nowplaying-cover|$url|1|2|3|data=$url"))
        assertEquals(url, embeddedRemoteCoverUrl("nowplaying-blur:$url:4.0:revision"))
        assertEquals(url, embeddedRemoteCoverUrl("playlist-row-cover|playlist:7|$url"))
        assertEquals(url, embeddedRemoteCoverUrl("mini|data=$url"))
        assertNull(embeddedRemoteCoverUrl(url))
        assertNull(embeddedRemoteCoverUrl("nowplaying-cover|$url|x|2|3"))
        assertNull(embeddedRemoteCoverUrl("nowplaying-blur:$url:strong:revision"))
        assertEquals(url, embeddedRemoteCoverUrl("playlist-row-cover|$url"))
        assertNull(embeddedRemoteCoverUrl("playlist-row-cover|$url|"))
        assertNull(embeddedRemoteCoverUrl("mini|data=file:///sdcard/a.jpg"))
        assertTrue(imageCacheKeyFallsBackToUrl("mini|data=$url", url))
        assertFalse(imageCacheKeyFallsBackToUrl("surface:$url", url))
        assertFalse(imageCacheKeyFallsBackToUrl("mini|data=${url}b", url))
    }

    @Test
    fun `a blur key that splits into more than one cover URL never falls back`() {
        val ambiguous = "https://covers.example/art:1.5:variant.jpg"
        val key = "nowplaying-blur:$ambiguous:4.0:revision"
        val delegate = realCache()
        write(delegate, "https://covers.example/art")
        write(delegate, ambiguous)

        assertNull(embeddedRemoteCoverUrl(key))
        assertNull(track(delegate).openSnapshot(key))
        val withPort = "https://covers.example:8443/art.jpg"
        assertEquals(withPort, embeddedRemoteCoverUrl("nowplaying-blur:$withPort:4.0:revision"))
        assertEquals(url, embeddedRemoteCoverUrl("playlist-row-cover|https://media.test/a|generation=1|$url"))
    }

    @Test
    fun `fallback aliases of the embedded URL are consulted too`() {
        val delegate = realCache()
        write(delegate, "https://legacy.test/cover")
        val disk = RetainingImageDiskCache(delegate, File(temporary.root, "aliases")) {
            if (it == "https://current.test/cover") listOf("https://legacy.test/cover") else emptyList()
        }

        requireNotNull(disk.openSnapshot("song|data=https://current.test/cover")).close()

        assertEquals(setOf("https://legacy.test/cover"), disk.knownKeys())
    }

    @Test
    fun `a row cover stored for one song before the update is found by its address`() {
        val delegate = realCache()
        val before = "playlist-row-cover|netease:42|root=1|revision=0|cover=$url|$url"
        val now = "playlist-row-cover|shared|root=1|$url"
        write(track(delegate), before)
        val disk = track(delegate)

        requireNotNull(disk.openSnapshot(now)).use {
            assertEquals("data:$before", disk.fileSystem.source(it.data).buffer().use { source -> source.readUtf8() })
        }
        assertNull(disk.openSnapshot("playlist-row-cover|shared|root=1|${url}b"))
        assertNull("只有列表封面这样找", disk.openSnapshot("netease:42|data=$url"))
        assertTrue(delegate.remove(before))
        assertNull(disk.openSnapshot(now))
    }

    @Test
    fun `a row cover stored under the legacy address of a server is found too`() {
        val current = "https://current.test/cover"
        val legacy = "https://legacy.test/cover"
        val delegate = realCache()
        val disk = RetainingImageDiskCache(delegate, File(temporary.root, "row-aliases")) {
            if (it == current) listOf(legacy) else emptyList()
        }
        write(disk, "playlist-row-cover|server:1|root=1|revision=0|cover=$legacy|$legacy")

        requireNotNull(disk.openSnapshot("playlist-row-cover|shared|root=1|$current")).close()
    }

    @Test
    fun `clearing an evicted surface key removes its unretained URL bytes and reports success`() = runTest {
        val delegate = realCache()
        val disk = track(delegate)
        val key = "nowplaying-cover|$url|1|2|3|data=$url"
        write(disk, key)
        write(disk, url)
        write(disk, "https://cover.example/kept")
        assertTrue(delegate.remove(key))

        val result = clearRetainingImageCache(loader(disk), setOf("https://cover.example/kept"))

        assertTrue(result.success)
        assertNull(delegate.openSnapshot(url))
        requireNotNull(disk.openSnapshot("https://cover.example/kept")).close()
    }

    @Test
    fun `clearing an evicted row while another row still shows the cover reports success`() = runTest {
        val delegate = realCache()
        val disk = track(delegate)
        val evicted = "playlist-row-cover|netease:42|root=1|revision=0|cover=$url|$url"
        val stored = "playlist-row-cover|netease:43|root=1|revision=0|cover=$url|$url"
        write(disk, evicted)
        write(disk, stored)
        write(disk, "https://cover.example/kept")
        assertTrue(delegate.remove(evicted))

        val result = clearRetainingImageCache(loader(disk), setOf("https://cover.example/kept"))

        assertTrue(result.success)
        assertNull(delegate.openSnapshot(stored))
        assertEquals(setOf("https://cover.example/kept"), disk.knownKeys() - evicted)
        requireNotNull(disk.openSnapshot("https://cover.example/kept")).close()
    }

    @Test
    fun `clearing a surface key keeps the legacy address a retained cover still uses`() = runTest {
        val current = "https://current.test/cover"
        val legacy = "https://legacy.test/cover"
        val delegate = realCache()
        val disk = RetainingImageDiskCache(delegate, File(temporary.root, "legacy-aliases")) {
            if (it == current) listOf(legacy) else emptyList()
        }
        val key = "netease:42|data=$current"
        write(disk, key)
        write(disk, legacy)

        val result = clearRetainingImageCache(loader(disk), setOf(legacy))

        assertTrue(result.success)
        assertNull(delegate.openSnapshot(key))
        requireNotNull(delegate.openSnapshot(legacy)).close()
    }

    @Test
    fun `retained URLs keep the surface keys that point at them`() = runTest {
        val disk = track(realCache())
        val key = "netease:42|data=$url"
        write(disk, key)
        write(disk, url)

        val result = clearRetainingImageCache(loader(disk), setOf(url))

        assertTrue(result.success)
        requireNotNull(disk.openSnapshot(key)).use {
            assertEquals("data:$key", disk.fileSystem.source(it.data).buffer().use { source -> source.readUtf8() })
        }
        requireNotNull(disk.openSnapshot(url)).close()
    }

    private fun track(delegate: DiskCache): RetainingImageDiskCache =
        RetainingImageDiskCache(delegate, File(temporary.root, "image-cache-keys"))

    private fun realCache(): DiskCache = DiskCache.Builder()
        .directory(temporary.newFolder())
        .maxSizeBytes(1024 * 1024)
        .build()

    private fun loader(disk: DiskCache): ImageLoader = mock(ImageLoader::class.java).also {
        `when`(it.diskCache).thenReturn(disk)
    }

    private fun write(disk: DiskCache, key: String) {
        val editor = requireNotNull(disk.openEditor(key))
        disk.fileSystem.sink(editor.metadata).buffer().use { it.writeUtf8("metadata:$key") }
        disk.fileSystem.sink(editor.data).buffer().use { it.writeUtf8("data:$key") }
        editor.commit()
    }
}
