package moe.ouom.neriplayer.data.local.songinfo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OnlineSongInfoStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.IO)
    private val file by lazy { File(folder.root, "nested/song-info.jsonl") }

    @After
    fun tearDown() {
        scope.coroutineContext[Job]?.cancel()
    }

    private fun video(id: Long = 7L) = SongItem(
        id = id, name = "【4K】晴天MV", artist = "搬运工", album = "Bilibili|BV$id", albumId = 0L, durationMs = 269_000L,
        coverUrl = "https://video/$id.jpg", channelId = "bilibili", audioId = id.toString()
    )

    private fun completed(id: Long = 7L) =
        video(id).copy(customName = "晴天", customArtist = "周杰伦", customCoverUrl = "https://album/cover.jpg")

    private fun store() = OnlineSongInfoStore(file, scope)

    private suspend fun OnlineSongInfoStore.awaitSize(size: Int) = withTimeout(5_000) { changes.first { it.size == size } }

    @Test
    fun `a renamed video keeps its name the next time the playlist is opened`() = runBlocking {
        store().remember(completed())

        val reopened = store().also { it.awaitSize(1) }
        val song = reopened.applyTo(listOf(video(), video(8L)))

        assertEquals(
            completed().copy(originalName = "【4K】晴天MV", originalArtist = "搬运工", originalCoverUrl = "https://video/7.jpg"),
            song.first()
        )
        assertEquals(video(8L), song.last())
    }

    @Test
    fun `a name a mod shows is never taken for the original one`() = runBlocking {
        val shown = SongLabels.remember(video(70_002L), video(70_002L).copy(name = "晴天 (模组)", coverUrl = "https://mod/cover.jpg"))
        val store = store()
        store.remember(completed(70_002L))

        val song = store.applyTo(shown)

        assertEquals("晴天" to "晴天 (模组)", song.customName to song.name)
        assertEquals("【4K】晴天MV" to "https://video/70002.jpg", song.originalName to song.originalCoverUrl)
    }

    @Test
    fun `restoring the original forgets it for good`() = runBlocking {
        val store = store()
        store.remember(completed())
        store.remember(video())
        store.remember(completed(8L))

        for (opened in listOf(store, store().loaded())) {
            assertEquals(video(), opened.applyTo(video()))
            assertNull("a copy from before is restored too", opened.refresh(completed()).customName)
            assertEquals("晴天", opened.applyTo(video(8L)).customName)
        }
    }

    @Test
    fun `a song that was never renamed takes no space`() = runBlocking {
        val store = store()
        assertTrue(store.remember(video()))
        assertFalse(file.exists())
        assertNull("but an older copy is known to be outdated", store.refresh(completed()).customName)
    }

    @Test
    fun `statistics give way to what was saved later`() = runBlocking {
        val store = store()
        val key = video().stableKey()
        // 统计里只有编号、专辑和播放那时候的名字
        val played = completed().copy(customName = "认错了", channelId = null, audioId = null)
        assertSame("nothing is known about it", played, store.latest(played, key))

        store.remember(completed())
        assertEquals(listOf("晴天", "【4K】晴天MV"), store.latest(played, key).run { listOf(customName, originalName) })
        val downloaded = played.copy(localFilePath = "/music/7.m4a")
        assertSame("a file keeps its own name", downloaded, store.latest(downloaded, key))

        store.remember(video())
        assertNull(store.latest(played, key).customName)
    }

    @Test
    fun `what the song already carries wins`() = runBlocking {
        val store = store()
        store.remember(completed())
        listOf(video().copy(customName = "我改的"), video().copy(customArtist = "我改的"), video().copy(customCoverUrl = "我改的"))
            .forEach { own -> assertSame(own, store.applyTo(own)) }
        val before = video().copy(originalName = "更早的", originalArtist = "更早的", originalCoverUrl = "更早的")
        assertEquals(setOf("更早的"), store.applyTo(before).run { setOf(originalName, originalArtist, originalCoverUrl) })
    }

    @Test
    fun `a torn line only loses itself`() = runBlocking {
        store().remember(completed())
        file.appendText("{\"key\":\"bro")
        store().also { it.awaitSize(1) }.remember(completed(8L))

        assertEquals(2, store().awaitSize(2).size)
    }

    @Test
    fun `repeating the same information writes nothing and old lines are cleaned up`() = runBlocking {
        val store = store()
        store.remember(completed())
        val once = file.length()
        store.remember(completed())
        assertEquals(once, file.length())

        repeat(300) { store.remember(completed().copy(customName = "晴天$it")) }
        val reopened = store().also { it.awaitSize(1) }
        reopened.remember(completed(8L))

        assertEquals(2, file.readLines().count(String::isNotBlank))
        assertEquals("晴天299", reopened.applyTo(video()).customName)
    }

    @Test
    fun `what could not be written is reported and written the next time`() = runBlocking {
        val inTheWay = File(folder.root, "nested").apply { writeText("x") }
        val store = store()

        assertFalse(store.remember(completed()))
        assertEquals("it still works until the app is closed", "晴天", store.applyTo(video()).customName)

        assertTrue(inTheWay.delete())
        assertTrue(store.remember(completed()))
        assertEquals("晴天", store().loaded().applyTo(video()).customName)
    }

    @Test
    fun `an older copy of the song catches up with later changes`() = runBlocking {
        val store = store()
        val older = completed().copy(customName = "认错了")
        assertSame("nothing is known about it", older, store.refresh(older))

        store.remember(completed())
        assertEquals("晴天", store.refresh(older).customName)
        store.remember(video())
        assertNull("restored in the meantime", store.refresh(older).customName)
        store.remember(completed().copy(customName = "七里香"))
        assertEquals("七里香", store.refresh(older).customName)
    }

    @Test
    fun `files on the device are not its business`() = runBlocking {
        val local = video().copy(
            album = "__local_files__", channelId = "local", mediaUri = "file:///music/a.mp3", localFilePath = "/music/a.mp3", customName = "晴天"
        )

        assertNull(OnlineSongInfoStore.keyOf(local))
        assertTrue(store().remember(local))
        assertSame(local, store().refresh(local))
        assertTrue(!file.exists())
    }
}
