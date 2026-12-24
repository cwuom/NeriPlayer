package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 应用里的收藏 */
internal class FakeFavorites : ModFavorites {
    val songs = MutableStateFlow<List<SongItem>?>(emptyList())
    override val changes = songs
    var full = false
    override suspend fun current() = songs.value
    override suspend fun add(songs: List<SongItem>) {
        if (full) throw IOException("no space left")
        this.songs.value = this.songs.value.orEmpty() + songs
    }
    override suspend fun remove(songs: List<SongItem>) {
        val gone = songs.map(SongItem::audioId)
        this.songs.value = this.songs.value.orEmpty().filter { it.audioId !in gone }
    }
}

class LikeSyncTest {
    private val favorites = FakeFavorites()
    private val told = mutableListOf<IOException>()

    /** 平台账号里喜欢的歌 */
    private val theirs = linkedSetOf<String>()
    private val writes = mutableListOf<String>()
    private val notes = mutableListOf<String>()
    private var broken: ((String) -> IOException?) = { null }
    private var silent = false
    private var asked = 0
    private var full = false
    private var unreadable = false
    private var hold: suspend () -> Unit = {}
    private var ledger = LikeLedger("a")

    private val platform = object : LikePlatform {
        override val modId = MOD
        override suspend fun like(song: SongItem, liked: Boolean) {
            val id = songIdOf(song, MOD)!!
            writes += "$id:$liked"
            broken(id)?.let { throw it }
            if (liked) theirs += id else theirs -= id
        }

        override suspend fun liked(songs: List<SongItem>): List<Boolean?> {
            asked += songs.size
            hold()
            return if (silent) emptyList() else songs.map { songIdOf(it, MOD).let { id -> if (id == "unsure") null else id in theirs } }
        }

        override fun note(message: String) { notes += message }
    }
    private val book = object : LikeBook {
        override suspend fun read() = if (unreadable) throw IOException("read error") else ledger
        override suspend fun write(ledger: LikeLedger) {
            if (full) throw IOException("no space left")
            this@LikeSyncTest.ledger = ledger
        }
    }
    private var sync = start()

    private fun start() = LikeSync(platform, favorites, book) { told += it }

    private fun song(id: String, mod: String = MOD) = ModSongRef(mod, id).let {
        SongItem(it.numericId, "歌 $id", "谁", "", 0L, 0L, null, it.mediaUri, channelId = ModSongRef.CHANNEL, audioId = it.audioId)
    }

    private fun mine() = favorites.songs.value.orEmpty().mapNotNull { songIdOf(it, MOD) }
    private fun set(vararg ids: String) { favorites.songs.value = ids.map(::song) }

    @Test
    fun aFavoriteIsLikedOnceAndAnUnfavoriteUndoesIt() = runBlocking {
        favorites.songs.value = listOf(song("1"), song("2", "someone.else"), SongItem(5, "晴天", "", "Netease", 0, 0, null))
        sync.push()
        sync.push()
        assertEquals("only the songs of this source", listOf("1:true"), writes)
        set()
        sync.push()
        assertEquals(listOf("1:true", "1:false"), writes)
        assertEquals(emptySet<String>(), ledger.shared)
    }

    @Test
    fun aFailedLikeKeepsTheFavoriteAndIsToldOnce() = runBlocking {
        broken = { IOException("offline") }
        set("1", "2")
        sync.push()
        assertEquals(listOf("1", "2"), mine())
        assertEquals("one message for the whole round", 1, told.size)
        sync.push()
        assertEquals("an unclear failure is not repeated by itself", listOf("1:true", "2:true"), writes)
        broken = { null }
        // 用户又改了主意，这次要写
        set("2")
        sync.push()
        assertEquals(listOf("1:true", "2:true", "1:false"), writes)
        // 重新启动以后再试，不再打扰
        sync = start()
        sync.push()
        assertEquals(setOf("2"), theirs)
        assertEquals(1, told.size)
        assertEquals(LikeLedger("a", setOf("2")), ledger)
    }

    @Test
    fun anUnreadableRecordPausesTheSyncInsteadOfSendingEverythingAgain() = runBlocking {
        ledger = LikeLedger("a", setOf("1"))
        unreadable = true
        set("1", "2")
        assertFalse(sync.check())
        sync.push()
        sync.look(song("3"))
        assertEquals(emptyList<String>(), writes)
        assertEquals("the platform is not asked either", 0, asked)
        assertEquals("the record is left alone", LikeLedger("a", setOf("1")), ledger)
        unreadable = false
        sync.push()
        assertEquals("only what is new", listOf("2:true"), writes)
    }

    @Test
    fun aFavoriteThatCannotBeSavedIsTriedAgain() = runBlocking {
        theirs += "1"
        favorites.full = true
        sync.look(song("1"))
        assertEquals(emptyList<String>(), mine())
        assertEquals("nothing is written down as done", LikeLedger("a"), ledger)
        favorites.full = false
        sync.look(song("1"))
        assertEquals(listOf("1"), mine())
        assertEquals("it was liked there already", emptyList<String>(), writes)
    }

    @Test
    fun aLargeCollectionIsCheckedPartByPart() = runBlocking {
        val ids = List(2_500) { "$it" }
        theirs += ids - setOf("5", "1500", "2400")
        ledger = LikeLedger("a", ids.toSet())
        set(*ids.toTypedArray())
        assertTrue(sync.check())
        assertEquals("only so many at once", 1_000, asked)
        assertEquals(setOf("5"), ids.toSet() - mine().toSet())
        // 应用重新打开以后也接着来，不会每次都从头问
        sync = start()
        sync.check()
        assertEquals(setOf("5", "1500"), ids.toSet() - mine().toSet())
        sync.check()
        assertEquals(setOf("5", "1500", "2400"), ids.toSet() - mine().toSet())
        assertEquals("the next round starts from the top", 0, ledger.next)
    }

    @Test
    fun aNewLikeOutsideThePartThatIsAskedStaysProtected() = runBlocking {
        val ids = List(1_001) { "$it" }
        theirs += ids - "1000"
        ledger = LikeLedger("a", ids.toSet() - "1000")
        set(*ids.toTypedArray())
        sync.push()
        assertEquals(listOf("1000:true"), writes)
        // 平台的列表还没跟上
        theirs -= "1000"
        sync.check()
        sync.check()
        assertTrue("it was only just written there", "1000" in mine())
    }

    @Test
    fun manyFailuresInARowStopTheRound() = runBlocking {
        broken = { IOException("limited") }
        set("1", "2", "3", "4", "5")
        sync.push()
        assertEquals(3, writes.size)
        assertEquals(1, told.size)
    }

    @Test
    fun anExpiredSignInStopsAtTheFirstSong() = runBlocking {
        broken = { ModCallException("expired", ModCallException.EXPIRED) }
        set("1", "2")
        sync.push()
        assertEquals(1, writes.size)
        broken = { null }
        sync.push()
        assertEquals("they are sent once the user signed in again", setOf("1", "2"), theirs)
    }

    @Test
    fun turningItOffIsNotAFailure() = runBlocking {
        broken = { LikesOffException() }
        set("1", "2")
        sync.push()
        assertEquals(1, writes.size)
        assertEquals(emptyList<IOException>(), told)
        assertEquals(LikeLedger("a"), ledger)
    }

    @Test
    fun songsUnlikedElsewhereLeaveTheFavorites() = runBlocking {
        theirs += "1"
        set("1", "2", "unsure")
        assertTrue(sync.check())
        assertEquals("a song that was never on the platform is not taken for removed", listOf("1", "2", "unsure"), mine())
        sync.push()
        assertEquals("already liked ones are not sent again", listOf("2:true", "unsure:true"), writes)
        sync.check()
        theirs -= setOf("1", "unsure")
        sync.check()
        assertEquals(listOf("2", "unsure"), mine())
        writes.clear()
        sync.push()
        assertEquals("the removal came from there", emptyList<String>(), writes)
    }

    @Test
    fun aListThatHasNotCaughtUpDoesNotRemoveANewFavorite() = runBlocking {
        set("1")
        sync.push()
        theirs.clear()
        sync.check()
        assertEquals(listOf("1"), mine())
        sync.check()
        assertEquals("the second time it is really gone", emptyList<String>(), mine())
    }

    @Test
    fun aModThatSaysEverythingIsGoneIsNotBelieved() = runBlocking {
        val ids = (1..30).map(Int::toString)
        theirs += ids
        set(*ids.toTypedArray())
        sync.check()
        theirs.clear()
        sync.check()
        assertEquals(30, mine().size)
        assertTrue(notes.single().contains("30"))
    }

    @Test
    fun theSongThatPlaysIsAddedWhenItIsLikedThere() = runBlocking {
        theirs += setOf("1", "2")
        sync.look(song("1"))
        assertEquals(listOf("1"), mine())
        set()
        sync.push()
        sync.look(song("1"))
        assertEquals("the user removed it here", emptyList<String>(), mine())
        assertFalse("1" in theirs)
        sync.look(song("3"))
        sync.look(SongItem(5, "晴天", "", "Netease", 0, 0, null))
        assertEquals(emptyList<String>(), mine())
    }

    @Test
    fun anAnswerThatDoesNotFitIsIgnored() = runBlocking {
        set("1")
        silent = true
        assertFalse(sync.check())
        sync.look(song("2"))
        assertEquals(2, notes.size)
        assertEquals(listOf("1"), mine())
    }

    /** 断网时放过一次的歌，恢复以后再放到要重新问 */
    @Test
    fun aSongThatCouldNotBeLookedUpIsAskedAboutAgain() = runBlocking {
        theirs += setOf("1", "2")
        silent = true
        sync.look(song("1"))
        assertEquals(emptyList<String>(), mine())
        silent = false
        sync.look(song("1"))
        assertEquals(listOf("1"), mine())

        val waiting = CompletableDeferred<Unit>()
        hold = { waiting.complete(Unit); awaitCancellation() }
        val skipped = launch { sync.look(song("2")) }
        waiting.await()
        skipped.cancelAndJoin()
        hold = {}
        sync.look(song("2"))
        assertEquals("skipping to the next song is no answer either", listOf("1", "2"), mine())
        sync.look(song("3"))
        val before = asked
        sync.look(song("3"))
        assertEquals("one answer is enough", before, asked)
    }

    /** 这里抛出去的话没有人接，整个应用都会退出 */
    @Test
    fun aFullDiskOnlyMeansItIsWrittenLater() = runBlocking {
        full = true
        theirs += "2"
        set("1")
        assertTrue(sync.check())
        sync.push()
        sync.look(song("2"))
        assertEquals("both sides still agree", setOf("1", "2"), theirs)
        assertEquals(listOf("1", "2"), mine())
        assertEquals(LikeLedger("a"), ledger)
        full = false
        set("2")
        sync.push()
        assertEquals("nothing was forgotten meanwhile", LikeLedger("a", setOf("2")), ledger)
    }

    @Test
    fun nothingHappensWhileTheFavoritesCannotBeRead() = runBlocking {
        ledger = LikeLedger("a", setOf("1"))
        sync = start()
        favorites.songs.value = null
        sync.push()
        assertFalse(sync.check())
        assertEquals(emptyList<String>(), writes)
    }

    private companion object {
        const val MOD = "com.example.test"
    }
}
