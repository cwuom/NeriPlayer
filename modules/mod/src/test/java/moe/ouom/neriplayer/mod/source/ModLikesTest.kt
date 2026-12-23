package moe.ouom.neriplayer.mod.source

import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 开关、登录和真的脚本接在一起 */
class ModLikesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val favorites = FakeFavorites()
    private val playing = MutableStateFlow<SongItem?>(null)
    private val told = CopyOnWriteArrayList<IOException>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        val likes = ModLikes(harness.manager, favorites, harness.clock::get) { _, error -> told += error }
        scope.launch { likes.keep(playing, MutableStateFlow(true)) }
    }

    @After
    fun tearDown() {
        scope.cancel()
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install() {
        harness.install(
            neri(
                """
                const theirs = new Set(['old'])
                let visits = 0
                neri.source({
                  name: 'Demo', search: async () => [],
                  login: { submit: async () => { if (visits++) theirs.clear(); return { name: 'a', session: 1 } }, logout: async () => {} },
                  like: async (song, liked) => {
                    console.log('like ' + song.id + ' ' + liked)
                    if (song.id === 'x') throw new Error('refused')
                    liked ? theirs.add(song.id) : theirs.delete(song.id)
                  },
                  liked: async (songs) => { console.log('liked ' + songs.length); return songs.map((song) => theirs.has(song.id)) },
                })
                """.trimIndent(), "permission source", "permission account"
            )
        )
    }

    private fun song(id: String) = ModSongRef(ID, id).let {
        SongItem(it.numericId, "歌 $id", "谁", "", 0L, 0L, null, it.mediaUri, channelId = ModSongRef.CHANNEL, audioId = it.audioId)
    }

    private fun lines(start: String) = harness.log(ID).lines().filter { it.startsWith(start) }

    @Test
    fun likesFollowTheFavoritesWhileTheSwitchIsOn() = runBlocking {
        install()
        favorites.songs.value = listOf(song("old"), song("1"))
        harness.manager.accounts.login(ID, emptyMap(), emptyList())
        assertEquals("nothing is asked before the user turns it on", emptyList<String>(), lines("like"))
        harness.manager.setSynced(ID, ModSync.Likes, true)
        harness.waitFor("the first round") { lines("like ").isNotEmpty() }
        assertEquals(listOf("like 1 true"), lines("like "))
        favorites.add(listOf(song("x")))
        harness.waitFor("the failure") { told.isNotEmpty() }
        assertTrue("refused" in told.single().message.orEmpty())
        assertEquals("the favorite stays", 3, favorites.songs.value?.size)
        playing.value = song("old2")
        harness.manager.setSynced(ID, ModSync.Likes, false)
        favorites.add(listOf(song("2")))
        Thread.sleep(200)
        assertFalse("like 2 true" in harness.log(ID))
    }

    @Test
    fun aDifferentAccountStartsOver() = runBlocking {
        install()
        harness.manager.writeLikes(ID, kotlinx.serialization.json.buildJsonObject {
            put("account", kotlinx.serialization.json.JsonPrimitive("b"))
            put("shared", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("old"))))
        })
        harness.manager.accounts.login(ID, emptyMap(), emptyList())
        harness.manager.setSynced(ID, ModSync.Likes, true)
        favorites.add(listOf(song("1")))
        harness.waitFor("the new favorite") { "like 1 true" in harness.log(ID) }
        assertFalse("what the other account liked is not undone in this one", "like old false" in harness.log(ID))
    }

    @Test
    fun aRecordThatCannotBeReadIsReadAgainLater() = runBlocking {
        install()
        // 换成同名的目录，读的时候就会出错
        val broken = File(folder.root, "$ID/likes.json").apply { mkdirs() }
        harness.manager.accounts.login(ID, emptyMap(), emptyList())
        harness.manager.setSynced(ID, ModSync.Likes, true)
        harness.waitFor("the read that fails") { "likes.json" in harness.log(ID) }
        assertTrue(broken.delete())
        favorites.add(listOf(song("1")))
        harness.waitFor("the sync goes on") { "like 1 true" in harness.log(ID) }
    }

    @Test
    fun theSameNameOnAnotherServerDoesNotEmptyTheFavorites() = runBlocking {
        install()
        favorites.songs.value = listOf(song("old"))
        val accounts = harness.manager.accounts
        accounts.login(ID, emptyMap(), listOf("one.example"))
        harness.manager.setSynced(ID, ModSync.Likes, true)
        harness.waitFor("both sides agree") { "\"old\"" in "${runBlocking { harness.manager.readLikes(ID) }}" }
        accounts.logout(ID)
        accounts.login(ID, emptyMap(), listOf("two.example"))
        harness.waitFor("the other server hears of it") { "like old true" in harness.log(ID) }
        assertEquals("the song is not there yet, but nobody took it back", 1, favorites.songs.value?.size)
        accounts.logout(ID)
        accounts.login(ID, emptyMap(), listOf("two.example"))
        harness.waitFor("somebody else with the same name on the same server") { lines("like old true").size == 2 }
        assertEquals(1, favorites.songs.value?.size)
    }
}
