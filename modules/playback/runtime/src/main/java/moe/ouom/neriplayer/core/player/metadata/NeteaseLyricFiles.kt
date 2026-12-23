package moe.ouom.neriplayer.core.player.metadata

import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * 网易云歌词的磁盘缓存，一首歌一个文件，存接口原样返回的内容
 *
 * 用户改过的歌词跟着歌曲存在别处，下载的歌词在下载目录；这里删掉的，下次播放会重新联网取
 */
internal class NeteaseLyricFiles(private val limit: Int = DEFAULT_LIMIT, private val writesPerTrim: Int = WRITES_PER_TRIM) {
    private val writes = AtomicInteger()

    fun file(directory: File, songId: Long): File = File(directory, "netease_$songId.json")

    fun write(directory: File, songId: Long, rawResponse: String) {
        directory.mkdirs()
        val target = file(directory, songId)
        val temporary = File(directory, ".${target.name}.tmp")
        temporary.writeText(rawResponse, Charsets.UTF_8)
        if (!temporary.renameTo(target)) {
            target.writeText(rawResponse, Charsets.UTF_8)
            temporary.delete()
        }
    }

    /** 清点一次要列出整个目录，每次启动后第一次写入、之后每写几百首才做 */
    fun trimDue(): Boolean = writes.getAndIncrement() % writesPerTrim == 0

    /** 太多时先删最久没用过的：从磁盘读出来的歌词会再写一遍，修改时间就是上次用到的时间 */
    fun trim(directory: File) {
        val files = directory.listFiles { file -> LYRIC_FILE_NAME.matches(file.name) } ?: return
        if (files.size <= limit) return
        // 多删一成，不用刚清完又超；先取出时间，排序时不再反复读文件信息
        files.map { it to it.lastModified() }
            .sortedBy { it.second }
            .take(files.size - limit + limit / 10)
            .forEach { it.first.delete() }
    }

    private companion object {
        const val DEFAULT_LIMIT = 5_000
        const val WRITES_PER_TRIM = 500
        val LYRIC_FILE_NAME = Regex("""netease_-?\d+\.json""")
    }
}
