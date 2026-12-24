package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.AudioFiles
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.KeptAudio
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

class KeptAudioTest {
    private val complete = mutableSetOf<String>()
    private var asked = 0
    private var clock = 0L
    private val kept = KeptAudio(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { ++clock }.apply {
        files = object : AudioFiles {
            override fun isComplete(cacheKey: String) = cacheKey in complete
        }
    }
    private val song = songs(1).single()

    private fun stream(quality: AudioQuality, replacement: Platform? = null, isPreview: Boolean = false) = ResolvedStream(
        "https://a.example/${quality.name}?token=1", fileExtension = "flac", bitrateKbps = 900, cacheKey = "${quality.name}$replacement",
        quality = quality, replacement = replacement, isPreview = isPreview
    )

    private suspend fun play(wanted: AudioQuality, asksFirst: Boolean = false, answer: () -> ResolvedStream): ResolvedStream =
        kept.orResolve(song, wanted, asksFirst) { asked++; answer() }

    private fun offline(): Nothing = throw NeriException(ErrorKind.OFFLINE, "offline")

    @Test
    fun aWholeCopyPlaysWithoutAskingAgain() = runTest {
        play(AudioQuality.LOSSLESS) { stream(AudioQuality.LOSSLESS) }
        // 只缓存了一部分，还得去要地址
        assertFalse(play(AudioQuality.LOSSLESS) { stream(AudioQuality.LOSSLESS) }.isKept)
        complete += "LOSSLESSnull"
        val again = play(AudioQuality.LOSSLESS) { offline() }
        assertTrue(again.isKept && again.isOnDevice && "token" !in again.url)
        assertEquals("LOSSLESSnull" to "flac", again.cacheKey to again.fileExtension)
        assertEquals(900 to AudioQuality.LOSSLESS, again.bitrateKbps to again.quality)
        // 换到移动网络，选的音质低一些，已有的更好，不再下载一份
        assertTrue(play(AudioQuality.HIGH) { stream(AudioQuality.HIGH) }.isKept)
        assertEquals(2, asked)
        assertFalse(play(AudioQuality.LOSSLESS, asksFirst = true) { stream(AudioQuality.LOSSLESS) }.isKept)
    }

    @Test
    fun aWorseCopyIsOnlyForWhenThePlatformCannotBeReached() = runTest {
        play(AudioQuality.STANDARD) { stream(AudioQuality.STANDARD) }
        complete += "STANDARDnull"
        assertEquals(AudioQuality.LOSSLESS, play(AudioQuality.LOSSLESS) { stream(AudioQuality.LOSSLESS) }.quality)
        assertEquals(AudioQuality.STANDARD, play(AudioQuality.LOSSLESS) { offline() }.quality)
        // 会员到期后平台只给试听，存着的整首更好
        assertTrue(play(AudioQuality.LOSSLESS) { stream(AudioQuality.LOSSLESS, isPreview = true) }.isKept)
        complete.clear()
        assertFailsWith<NeriException> { play(AudioQuality.LOSSLESS) { offline() } }
        assertTrue(play(AudioQuality.LOSSLESS) { stream(AudioQuality.LOSSLESS, isPreview = true) }.isPreview)
    }

    @Test
    fun surroundAndReplacementsDoNotStickAround() = runTest {
        play(AudioQuality.SURROUND) { stream(AudioQuality.SURROUND) }
        play(AudioQuality.HIRES) { stream(AudioQuality.HIRES, replacement = Platform.BILIBILI) }
        complete += listOf("SURROUNDnull", "HIRESBILIBILI")
        assertFalse(play(AudioQuality.LOSSLESS) { stream(AudioQuality.LOSSLESS) }.isKept)
        assertTrue(play(AudioQuality.SURROUND) { offline() }.isKept)
        // 替代的声音只在平台放不了时才用，自己平台的优先
        assertEquals("SURROUNDnull", play(AudioQuality.STANDARD) { offline() }.cacheKey)
        complete -= "SURROUNDnull"
        assertEquals(Platform.BILIBILI, play(AudioQuality.STANDARD) { offline() }.replacement)
    }
}
