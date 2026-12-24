package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.server.ServerLibrary
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicCoverReference

class ServerLibraryTest {
    private val server = PretendServer()
    private val api = SubsonicApi(server.http)
    private val library = ServerLibrary(CoroutineScope(Dispatchers.Default), api, server.client)
    private val commute = CollectionRef(Platform.SUBSONIC, CollectionKind.PLAYLIST, "$HOME/p1", "通勤", isEditable = true)

    private fun serverTest(block: suspend () -> Unit) = runTest {
        api.setAccounts(listOf(server.account))
        library.accounts.set(listOf(server.account))
        block()
    }

    private fun song(id: String) = Song(Platform.SUBSONIC, "$HOME/$id", "歌$id", "某人", durationMs = 200_000)

    @Test
    fun onlyOwnPlaylistsCanBeChanged() = serverTest {
        val (own, other) = api.playlists(HOME)
        assertTrue(own.isEditable)
        assertFalse(other.isEditable)
        assertEquals(listOf("$HOME/p1"), library.ownPlaylists(HOME).map { it.id })
        server.answers["getPlaylists"] = { """"playlists":{"playlist":[{"id":"p3","name":"智能","owner":"neri","readonly":true},{"id":"p4","name":"共享","owner":"other","readonly":false}]}""" }
        assertEquals(listOf(false, true), api.playlists(HOME).map { it.isEditable }, "新的服务器自己说能不能改")
    }

    @Test
    fun songsGoInOnceAndComeOutByRow() = serverTest {
        assertEquals(1, library.addToPlaylist(commute, listOf(song("s2"), song("s3"), song("s3"))))
        assertEquals(listOf("s1", "s2", "s3"), server.playlists[0].songs)
        assertEquals(0, library.addToPlaylist(commute, listOf(song("s1"))))
        assertEquals(1, library.removeFromPlaylist(commute, listOf(song("s2"))))
        assertEquals(listOf("s1", "s3"), server.playlists[0].songs)
        assertEquals(listOf("$HOME/s1", "$HOME/s3"), api.detail(commute).songs.map { it.id })
    }

    @Test
    fun changesShowUpInTheOpenPage() = serverTest {
        library.renamePlaylist(commute, " 上班路上 ")
        library.setPlaylistPublic(commute, true)
        val shown = api.detail(commute).ref
        assertEquals("上班路上" to true, shown.title to shown.isPublic)
        assertEquals(ErrorKind.NAME_INVALID, assertFailsWith<NeriException> { library.renamePlaylist(commute, "  ") }.kind)
        library.deletePlaylist(commute)
        assertEquals(listOf("p2"), server.playlists.map { it.id })
    }

    /** 参数都写在地址里，歌多时要分几次才放得下 */
    @Test
    fun longPlaylistsAreSentInParts() = serverTest {
        val station = song("r1").copy(id = "radio:$HOME/r1")
        val foreign = Song(Platform.NETEASE, "1", "别处的歌", "某人")
        library.createPlaylist(HOME, "很长", (1..150).map { song("s$it") } + station + foreign)
        val made = server.playlists.single { it.name == "很长" }
        assertEquals((1..150).map { "s$it" }, made.songs)
        assertTrue(server.count("updatePlaylist") > 0)
    }

    @Test
    fun starsAndRatingsAreReadBackFromTheServer() = serverTest {
        val album = CollectionRef(Platform.SUBSONIC, CollectionKind.ALBUM, "$HOME/al1", "某专辑")
        assertFalse(library.isStarred(album))
        library.setStarred(album, true)
        assertTrue(library.isStarred(album))
        assertEquals(listOf("$HOME/al1"), library.starredAlbums(HOME).map { it.id })
        library.setStarred(album, false)
        assertFalse(library.isStarred(album))
        assertEquals(0, library.rating(song("s1")))
        library.setRating(song("s1"), 4)
        assertEquals(4, library.rating(song("s1")))
    }

    @Test
    fun genresComeInPages() = serverTest {
        server.answers["getGenres"] = { """"genres":{"genre":[{"value":"J-Pop","songCount":130},{"value":"空的","songCount":0},{"value":"R&B / Soul","songCount":2}]}""" }
        server.answers["getSongsByGenre"] = { url ->
            val offset = url.queryParameter("offset")!!.toInt()
            """"songsByGenre":{"song":[${(offset + 1..minOf(130, offset + url.queryParameter("count")!!.toInt())).joinToString(",") { server.song("s$it") }}]}"""
        }
        val (pop, soul) = library.genres(HOME)
        assertEquals("$HOME/R&B / Soul", soul.id)
        val first = api.detail(pop)
        assertEquals(100 to "100", first.songs.size to first.next)
        val second = api.genreSongs(pop, 100)
        assertEquals(30, second.songs.size)
        assertFalse(second.hasMore)
        api.genreSongs(soul, 0)
        assertEquals("R&B / Soul", server.last("getSongsByGenre").queryParameter("genre"), "名字里的斜杠和符号不能断开")
    }

    @Test
    fun similarSongsLeaveOutTheOneTheyStartFrom() = serverTest {
        server.answers["getSimilarSongs"] = { """"similarSongs":{"song":[${server.song("s1")},${server.song("s7")}]}""" }
        assertEquals(listOf("$HOME/s7"), library.similarSongs(song("s1")).map { it.id })
        assertEquals(listOf("$HOME/s7"), library.similarSongs(commute).map { it.id }, "从第一首出发")
        assertEquals("s1", server.last("getSimilarSongs").queryParameter("id"))
    }

    @Test
    fun anArtistPageShowsWhatItCanGet() = serverTest {
        val artist = CollectionRef(Platform.SUBSONIC, CollectionKind.ARTIST, "$HOME/a1", "某人")
        server.answers["getTopSongs"] = { """"topSongs":{"song":[${server.song("s5")}]}""" }
        server.answers["getArtistInfo2"] = { "error:0" }
        assertEquals(listOf("$HOME/s5"), library.about(artist).songs.map { it.id })
        server.answers["getTopSongs"] = { "error:0" }
        assertFailsWith<NeriException> { library.about(artist) }
        server.answers["getArtistInfo2"] = { """"artistInfo2":{"biography":"唱歌的人 <a href='https://x'>更多</a>","similarArtist":[{"id":"a2","name":"另一位","albumCount":3}]}""" }
        val about = library.about(artist)
        assertFalse("<a" in about.biography)
        assertTrue(about.biography.startsWith("唱歌的人"))
        assertEquals("$HOME/a2" to 3, about.similar.single().let { it.id to it.trackCount })
    }

    @Test
    fun stationsPlayWithoutAnEnd() = serverTest {
        server.answers["getInternetRadioStations"] =
            { """"internetRadioStations":{"internetRadioStation":[{"id":"r/1","name":"夜间电台","streamUrl":"https://radio.example.com/live","homePageUrl":"https://radio.example.com"}]}""" }
        val station = library.stations(HOME).single()
        assertTrue(station.isStation)
        assertEquals("夜间电台" to 0L, station.title to station.durationMs)
        val stream = library.stationStream(station)
        assertEquals("https://radio.example.com/live" to true, stream.url to stream.isLive)
        val synced = assertNotNull(SongMapping.toSync(station))
        assertEquals("neri-server://$HOME/radio/ci8x", synced.mediaUri)
        assertEquals(station.key to 0L, SongMapping.toSong(synced).let { it.key to it.durationMs })
        assertTrue(library.similarSongs(station).isEmpty())
        server.answers["getInternetRadioStations"] = { """"internetRadioStations":{}""" }
        assertEquals(ErrorKind.UNAVAILABLE, assertFailsWith<NeriException> { library.stationStream(station) }.kind)
    }

    @Test
    fun theQueueMovesBetweenDevices() = serverTest {
        assertNull(library.savedQueue(HOME))
        val foreign = Song(Platform.NETEASE, "1", "别处的歌", "某人")
        assertEquals(2, library.saveQueue(HOME, listOf(foreign, song("s1"), song("s2")), 2, 61_500))
        val sent = server.last("savePlayQueue")
        assertEquals(listOf("s1", "s2"), sent.queryParameterValues("id"))
        assertEquals("s2" to "61500", sent.queryParameter("current") to sent.queryParameter("position"))
        server.answers["getPlayQueue"] = { """"playQueue":{"current":"s2","position":61500,"changedBy":"另一台","entry":[${server.song("s1")},${server.song("s2")}]}""" }
        val queue = assertNotNull(library.savedQueue(HOME))
        assertEquals(listOf("$HOME/s1", "$HOME/s2"), queue.songs.map { it.id })
        assertEquals(Triple(1, 61_500L, "另一台"), Triple(queue.index, queue.positionMs, queue.savedBy))
    }

    @Test
    fun aServerWithoutSharingSaysSo() = serverTest {
        server.answers["createShare"] = { """"shares":{"share":[{"id":"x","url":"https://music.example.com/share/x"}]}""" }
        assertEquals("https://music.example.com/share/x", library.shareLink(song("s1")))
        server.answers["createShare"] = { "error:50" }
        assertEquals(ErrorKind.FORBIDDEN, assertFailsWith<NeriException> { library.shareLink(commute) }.kind)
        server.answers["createShare"] = { "http:501" }
        assertEquals(ErrorKind.SHARING_OFF, assertFailsWith<NeriException> { library.shareLink(commute) }.kind)
    }

    @Test
    fun lyricsKeepTheTimeOfEachWord() = serverTest {
        server.answers["getLyricsBySongId"] = {
            """"lyricsList":{"structuredLyrics":[{"lang":"zh","synced":true,"line":[{"start":1000,"value":"你好"},{"start":3000,"value":"再见"}],"cueLine":[{"index":0,"start":1000,"end":2000,"value":"你好","cue":[{"start":1000,"byteStart":0,"byteEnd":2,"value":"你"},{"start":1500,"byteStart":3,"byteEnd":5,"value":"好"}]}]}]}"""
        }
        val lines = library.lyrics(song("s1"))
        assertEquals(listOf("你好", "再见"), lines.map { it.text })
        assertEquals(listOf(1000L, 1500L), lines[0].words.orEmpty().map { it.startTimeMs })
        assertEquals("true", server.last("getLyricsBySongId").queryParameter("enhanced"), "不说清楚，服务器就只给整行的时间")
    }

    @Test
    fun coversWrittenByOtherDevicesAreAskedWithOurOwnLogin() = serverTest {
        val written = SubsonicCoverReference.create(library.accounts.profiles.value.single(), "c1")
        assertTrue("#neri-cover=" in written && "secret" !in written)
        assertEquals("subsonic-cover:$HOME/c1", library.coverReference(written))
        assertNull(library.coverReference("https://music.example.com/cover.jpg"))
        library.accounts.set(emptyList())
        assertNull(library.coverReference(written))
    }

    @Test
    fun aMissingAccountAsksToSignIn() = serverTest {
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { library.stations("gone") }.kind)
    }
}
