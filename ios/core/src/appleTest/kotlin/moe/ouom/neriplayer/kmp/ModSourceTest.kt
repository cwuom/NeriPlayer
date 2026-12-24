package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.mod.ModTroubleKind
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

/** 模组自己的歌：搜索、浏览、取地址和歌词 */
internal class ModSourceTest : ModTestCase() {
    private fun modSong(id: String) = song(ModSongRef("com.example.radio", id).audioId).copy(platform = Platform.MOD)

    @Test
    fun aSongOfAModIsPlayedFromTheAddressTheModGives() = withMods {
        install(RADIO)
        val stream = core.resolveForDownload(modSong("a"), AudioQuality.LOSSLESS)
        assertEquals("https://cdn.example.com/a.flac?q=lossless#neri-mod=com.example.radio", stream.url)
        assertEquals("flac" to AudioQuality.LOSSLESS, stream.fileExtension to stream.quality)
        // 模组只声明了两档，更高的往下取
        assertEquals(stream.url, core.resolveForDownload(modSong("a"), AudioQuality.MASTER).url)
        val standard = core.resolveForDownload(modSong("a"), AudioQuality.STANDARD)
        assertEquals("mp3" to AudioQuality.STANDARD, standard.fileExtension to standard.quality)
        assertTrue(standard.cacheKey != stream.cacheKey)
    }

    @Test
    fun aModCannotSendThePlayerWhereItMayNotGo() = withMods {
        val id = install(RADIO)
        listOf("elsewhere", "home", "reserved", "nothing").forEach { song ->
            assertEquals(ErrorKind.MOD, assertFailsWith<NeriException>(song) { core.resolveForDownload(modSong(song), AudioQuality.HIGH) }.kind)
        }
        val trouble = core.mods.trouble(modSong("nothing"))
        assertEquals(ModTroubleKind.UNPLAYABLE, trouble?.kind)
        assertTrue("sold out" in trouble!!.detail, trouble.detail)
        core.mods.setOn(id, false)
        until("the mod is off") { !mod(id).isOn }
        assertEquals(ModTroubleKind.MISSING_MOD, trouble { core.resolveForDownload(modSong("a"), AudioQuality.HIGH) })
    }

    @Test
    fun theLyricsOfASongComeFromItsMod() = withMods {
        install(RADIO)
        val lyrics = core.lyrics.load(modSong("a"), null)
        assertEquals(LyricSource.MOD, lyrics.source)
        assertEquals(listOf("one" to "一", "two" to "二"), lyrics.lines.map { it.text to it.translation })
    }

    private companion object {
        val RADIO = """
            /**
             * @neri 1
             * @id com.example.radio
             * @name 示例电台
             * @permission network *.example.com
             * @permission source
             */
            const elsewhere = { elsewhere: 'https://other.com/a.mp3', home: 'http://192.168.1.2/a.mp3', reserved: 'https://a.example.com.invalid/a.mp3' }
            neri.source({
              name: '电台',
              qualities: ['standard', 'lossless'],
              search: async (query, page) => ({ items: [], hasMore: false }),
              lyric: async (song) => ({ lyric: '[00:01.00]one\n[00:02.00]two', translated: '[00:01.00]一\n[00:02.00]二' }),
              url: async (song, quality) => {
                if (elsewhere[song.id]) return elsewhere[song.id]
                if (song.id === 'nothing') throw new Error('sold out')
                return { url: 'https://cdn.example.com/' + song.id + (quality === 'lossless' ? '.flac' : '.mp3') + '?q=' + quality, quality }
              }
            })
        """.trimIndent()
    }
}
