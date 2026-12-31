package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform

class DislikeArtistsTest {
    private val uploader = ArtistRef("7", "AC/DC")
    private val video = song("BV7", platform = Platform.BILIBILI).copy(artist = uploader.name, artists = listOf(uploader))

    @Test
    fun markedUploaderKeepsItsSourceAcrossReloads() = runTest {
        val context = Device("手机") { 1_790_000_000_000L }.context
        assertTrue(Dislikes(context, this).toggleArtist(artist = uploader, song = video))
        val dislikes = Dislikes(context, this)
        dislikes.load()
        assertTrue(dislikes.isArtistMarked(uploader, video))
        assertFalse(dislikes.isMarked(uploader))
        val screen = dislikes.screen()
        assertFalse(screen.allows(video))
        assertFalse(screen.allows(video.copy(artists = listOf(uploader.copy(name = "改过名")))))
        assertFalse(screen.allows(video.copy(artists = emptyList())))
        assertTrue(screen.allows(video.copy(artists = listOf(uploader.copy(id = "9")))))
        assertTrue(screen.allows(video.copy(platform = Platform.NETEASE)))
        assertTrue(screen.allows(video.copy(platform = Platform.NETEASE, artists = emptyList())))
        assertFalse(dislikes.toggleArtist(artist = uploader, song = video))
        assertTrue(screen.allows(video))
    }

    @Test
    fun existingNeteaseNumbersStaySeparateEvenWhenBothNameAndIdCoincide() = runTest {
        val dislikes = Dislikes(Device("手机") { 1_790_000_000_000L }.context, this)
        assertTrue(dislikes.toggle(uploader, null))
        assertFalse(dislikes.isArtistMarked(uploader, video))
        assertTrue(dislikes.screen().allows(video))
        assertTrue(dislikes.toggleArtist(artist = uploader, song = video))
        assertFalse(dislikes.toggleArtist(artist = uploader, song = video))
        assertTrue(dislikes.isMarked(uploader))
        assertFalse(dislikes.screen().allows(video.copy(platform = Platform.NETEASE)))
    }

    @Test
    fun namesWithoutNumbersAreScopedButLegacyNameMarksCanStillBeRemoved() = runTest {
        val dislikes = Dislikes(Device("手机") { 1_790_000_000_000L }.context, this)
        val unknown = uploader.copy(id = "0")
        val withoutId = video.copy(artists = listOf(unknown))
        assertTrue(dislikes.toggleArtist(artist = unknown, song = withoutId))
        assertFalse(dislikes.screen().allows(video))
        assertTrue(dislikes.screen().allows(video.copy(platform = Platform.NETEASE)))
        assertFalse(dislikes.toggleArtist(artist = uploader, song = video))
        assertTrue(dislikes.toggle(unknown, null))
        assertTrue(dislikes.isArtistMarked(uploader, video))
        assertFalse(dislikes.toggleArtist(artist = uploader, song = video))
        assertTrue(dislikes.screen().allows(video))
    }
}
