package moe.ouom.neriplayer.core.mod.source

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

class ModSavesTest {
    private val steps = mutableListOf<String>()
    private val library = mutableSetOf<Any?>()
    private val refused = mutableListOf<String>()
    private var readable = true
    private var frozen = false
    private var offered = true
    private var offline = false
    private val repository = mock(FavoritePlaylistRepository::class.java, Answer { call ->
        val values = call.arguments
        when (call.method.name) {
            "awaitInitialized" -> readable
            "isFavorite" -> values[0] in library
            "addFavorite" -> Unit.also {
                steps += "keep ${values[1]} from ${values[4]} as ${values[5]}"
                if (!frozen) library += values[0]
            }
            "removeFavorite" -> Unit.also {
                steps += "drop ${values[1]}"
                library -= values[0]
            }
            "updateFavoriteMeta" -> Unit.also { steps += "update ${values[1]}" }
            else -> null
        }
    })
    private val collections = mock(ModCollections::class.java, Answer { call ->
        when (call.method.name) {
            "canSave" -> offered
            "save" -> Unit.also {
                if (offline) throw IOException("offline")
                steps += "tell ${call.arguments[1]}"
            }
            else -> null
        }
    })
    private val saves = ModSaves(collections, { repository }) { target, error -> refused += "${target.title}: ${error.message}" }
    private val album = ModTarget("a.b", ModTargetKind.Album, "x-1", "专辑", "歌手", songCount = 9)

    @Test
    fun theLibraryIsChangedFirstAndThenThePlatform() = runBlocking {
        saves.set(album, saved = true)
        saves.set(album, saved = false)
        assertEquals(listOf("keep 专辑 from mod-album:a.b as x-1", "tell true", "drop mod-album:a.b", "tell false"), steps)
        assertTrue(refused.isEmpty())
    }

    @Test
    fun aPlatformThatFailsDoesNotTakeTheFavoriteAway() = runBlocking {
        offline = true
        saves.set(album, saved = true)
        assertEquals(listOf("专辑: offline"), refused)
        assertEquals("it stays saved in the app", 1, library.size)
    }

    @Test
    fun nothingIsToldWhenThePlatformCannotOrShouldNotKnow() = runBlocking {
        offered = false
        saves.set(album, saved = true)
        offered = true
        saves.set(album, saved = false, tellPlatform = false)
        assertEquals(listOf("keep 专辑 from mod-album:a.b as x-1", "drop mod-album:a.b"), steps)
    }

    @Test
    fun thePlatformIsNotToldWhenTheLibraryCouldNotBeChanged() {
        frozen = true
        assertTrue(runCatching { runBlocking { saves.set(album, saved = true) } }.exceptionOrNull() is IOException)
        readable = false
        assertTrue(runCatching { runBlocking { saves.set(album, saved = false) } }.exceptionOrNull() is IOException)
        assertEquals(listOf("keep 专辑 from mod-album:a.b as x-1"), steps)
    }

    @Test
    fun aRenamedOrDeletedPlaylistIsFollowed() = runBlocking {
        saves.refresh(album.copy(title = "新名字"))
        saves.forget(album)
        assertEquals(listOf("update 新名字", "drop mod-album:a.b"), steps)
    }

    @Test
    fun whatWasSavedCanBeOpenedAgain() {
        for (kind in listOf(ModTargetKind.Playlist, ModTargetKind.Album, ModTargetKind.Artist)) {
            val target = album.copy(kind = kind, id = "编号 / 1", coverUrl = "https://a.b/c.jpg")
            assertEquals(target, target.toFavorite().toModTarget())
        }
        assertEquals("nothing is known about the songs", null, album.copy(songCount = null).toFavorite().toModTarget()!!.songCount)
        assertEquals("", album.copy(subtitle = " ").toFavorite().toModTarget()!!.subtitle)
        val ids = ModTargetKind.entries.filter(ModTargetKind::savable).map { with(album.copy(kind = it).toFavorite()) { id to source } }
        assertEquals("the same id may be a playlist and an album", 3, ids.toSet().size)
    }

    @Test
    fun savedItemsOfBuiltInPlatformsAreLeftAlone() {
        val netease = FavoritePlaylist(1, "a", null, 3, "netease", songs = emptyList())
        assertNull(netease.toModTarget())
        assertNull("the id got lost", netease.copy(source = "mod-playlist:a.b").toModTarget())
        assertNull(SavedSource.of("mod-artist:"))
        assertEquals(SavedSource("a.b", ModTargetKind.Artist), SavedSource.of("mod-artist:a.b"))
    }
}
