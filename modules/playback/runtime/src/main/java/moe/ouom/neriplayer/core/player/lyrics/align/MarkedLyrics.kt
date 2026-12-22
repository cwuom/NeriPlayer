package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.IOException

/**
 * 用户做过同一种选择的歌词，例如选了“重新校准”的。按歌词的内容记，认不出是哪首歌
 *
 * 是用户的选择，不能放在缓存里。改主意就去掉；太多时先忘掉最早的
 */
internal class MarkedLyrics(private val file: File, private val limit: Int = DEFAULT_LIMIT) {
    private val stored = MutableStateFlow(read())

    /** 最近选的在最后 */
    val fingerprints: StateFlow<List<String>> = stored.asStateFlow()

    @Synchronized
    fun add(fingerprint: String) = save((stored.value - fingerprint).takeLast(limit - 1) + fingerprint)

    @Synchronized
    fun remove(fingerprint: String) = save(stored.value - fingerprint)

    /** 存不下只影响下次打开 */
    private fun save(fingerprints: List<String>) {
        stored.value = fingerprints
        try {
            file.writeTextAtomically(fingerprints.joinToString("\n"))
        } catch (error: IOException) {
            NPLogger.w(TAG, "lyric choices were not stored: ${file.name}", error)
        }
    }

    private fun read(): List<String> = try {
        if (file.isFile) file.readLines().filter(String::isNotBlank) else emptyList()
    } catch (error: IOException) {
        NPLogger.w(TAG, "lyric choices could not be read: ${file.name}", error)
        emptyList()
    }

    private companion object {
        const val TAG = "LyricAlign"
        const val DEFAULT_LIMIT = 2_000
    }
}
