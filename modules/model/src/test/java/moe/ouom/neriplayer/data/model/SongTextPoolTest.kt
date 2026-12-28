package moe.ouom.neriplayer.data.model

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SongTextPoolTest {
    /** 以后给 [SongItem] 加了文字字段却没放进池子，这里会指出是哪一个 */
    @Test
    fun `two songs with the same text keep one copy of every field`() {
        val pool = SongTextPool()
        val first = pool.share(filledSong())
        val second = pool.share(filledSong())

        assertEquals(filledSong(), first)
        assertEquals(first, second)
        val texts = SongItem::class.java.methods.filter { getter ->
            getter.name.startsWith("get") && getter.returnType == String::class.java && getter.parameterCount == 0
        }
        assertTrue("found only ${texts.size} fields", texts.size >= 29)
        texts.forEach { getter -> assertSame(getter.name, getter.invoke(first), getter.invoke(second)) }
        assertSame(first.neteaseArtists, second.neteaseArtists)
        assertSame(first.modInfo, second.modInfo)
        assertSame(first.syncMembershipTokens!!.single().deviceId, second.syncMembershipTokens!!.single().deviceId)
    }

    /** 够长的歌词由 [SyncLyricTexts] 长期共用，短的只在这次读取里共用 */
    @Test
    fun `short and long lyrics are kept once`() {
        listOf(1, 63, 64, 200).forEach { length ->
            val pool = SongTextPool()
            fun lyric() = String(CharArray(length) { 'a' })
            assertSame("$length", pool.shareLyric(lyric()), pool.shareLyric(lyric()))
        }
        assertNull(SongTextPool().shareLyric(null))
    }

    @Test
    fun `an old record with missing parts can still be read`() {
        val gson = Gson()
        val withoutArtistName = song("album", gson.fromJson("[{\"id\":1},null]", object : TypeToken<List<NeteaseArtistSummary>>() {}.type))
        val withoutModArtist = song("album", null).copy(modInfo = gson.fromJson("{\"artists\":[{\"id\":\"1\"}]}", ModSongInfo::class.java))
        val pool = SongTextPool()

        listOf(withoutArtistName, withoutModArtist).forEach { broken ->
            assertEquals(broken, pool.share(broken))
            assertSame("the rest is still shared", pool.share(song("album", null)).album, pool.share(broken).album)
        }
        assertSame("the next song is not affected", pool.share(filledSong()).album, pool.share(filledSong()).album)
    }

    @Test
    fun `songs that differ keep their own text`() {
        val pool = SongTextPool()
        val first = pool.share(song("same album", listOf(NeteaseArtistSummary(1L, "one"))))
        val second = pool.share(song("same album", listOf(NeteaseArtistSummary(2L, "one"))))

        assertSame(first.album, second.album)
        assertSame(first.neteaseArtists!!.single().name, second.neteaseArtists!!.single().name)
        assertEquals(listOf(1L, 2L), listOf(first, second).map { it.neteaseArtists!!.single().id })
    }

    @Test
    fun `missing values stay missing`() {
        val shared = SongTextPool().share(song("album", null))

        assertNull(shared.coverUrl)
        assertNull(shared.neteaseArtists)
        assertEquals(emptyList<NeteaseArtistSummary>(), SongTextPool().share(song("album", ArrayList())).neteaseArtists)
    }

    @Test
    fun `a new pool does not remember the texts of an earlier one`() {
        val first = SongTextPool().share(song("album", null))
        val second = SongTextPool().share(song("album", null))

        assertNotSame(first.album, second.album)
    }

    private fun song(album: String, artists: List<NeteaseArtistSummary>?) = SongItem(
        id = 1L, name = "name", artist = "artist", album = String(album.toCharArray()), albumId = 2L,
        durationMs = 3L, coverUrl = null, neteaseArtists = artists
    )

    /** 每个文字字段都有自己的内容，每次调用都是新的字符串 */
    private fun filledSong(): SongItem {
        val constructor = SongItem::class.java.constructors.filterNot { it.isSynthetic }.maxBy { it.parameterCount }
        val values = constructor.parameterTypes.mapIndexed { index, type ->
            when (type) {
                String::class.java -> String("text of field $index ".padEnd(80, '-').toCharArray())
                Long::class.javaPrimitiveType -> index.toLong()
                else -> null
            }
        }
        return (constructor.newInstance(*values.toTypedArray<Any?>()) as SongItem).copy(
            neteaseArtists = listOf(NeteaseArtistSummary(7L, String("artist".toCharArray()))),
            modInfo = ModSongInfo(
                artists = listOf(ModArtistLink("artist-1", "mod artist")), albumId = "album-1",
                badges = listOf(ModBadge("Hi-Res", "gold")), disabled = "not available"
            ),
            syncMembershipTokens = listOf(SyncCausalToken(String("device".toCharArray()), 1L))
        )
    }
}
