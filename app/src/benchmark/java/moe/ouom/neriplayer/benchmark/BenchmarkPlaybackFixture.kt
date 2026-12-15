package moe.ouom.neriplayer.benchmark

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.system.Os
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem

// 本地歌单名最多 10 个字符
internal const val BENCHMARK_PLAYLIST_NAME = "NeriBench"

// 与真实大歌单同量级，点歌路径上任何按队列长度线性的主线程工作都会暴露出来
private const val SONG_COUNT = 2_000
private const val COVER_COUNT = 8
// 网易云等平台的原图常在 1000px 以上，封面解码成本要和线上一致
private const val COVER_SIZE_PX = 1_200
private const val TONE_SECONDS = 30
private const val SAMPLE_RATE = 22_050
private const val TONE_DATA_BYTES = TONE_SECONDS * SAMPLE_RATE * 2
private const val WAV_HEADER_BYTES = 44
private const val LYRIC_LINES = 60
private const val SONG_ID_BASE = 9_000_000_000L

/** 生成本地音频、封面和带歌词的大歌单；已存在时直接复用，保证每轮测量输入一致 */
internal suspend fun prepareBenchmarkPlaylist(context: Context) {
    val repository = LocalPlaylistRepository.getInstance(context)
    repository.awaitInitialized()
    val existing = repository.playlists.value.filter { it.name == BENCHMARK_PLAYLIST_NAME }
    if (existing.any { it.songs.size == SONG_COUNT }) return
    // 被改动过的旧歌单先删掉：同名歌单还在时新歌单会被改名，旅程按名字找到的仍是旧的
    existing.forEach { repository.deletePlaylist(it.id) }
    val mediaDir = File(context.filesDir, "benchmark-media").apply { mkdirs() }
    val audio = File(mediaDir, "tone.wav").also {
        // 长度不对说明上次写到一半就失败了
        if (it.length() != (WAV_HEADER_BYTES + TONE_DATA_BYTES).toLong()) it.writeAtomically(::writeTone)
    }
    val covers = (0 until COVER_COUNT).map { index ->
        File(mediaDir, "cover-$index.png").also {
            if (!it.exists()) it.writeAtomically { partial -> writeCover(partial, index) }
        }
    }
    val songs = (0 until SONG_COUNT).map { index ->
        val id = SONG_ID_BASE + index
        // 无标签 WAV 播放后会按文件名回填歌名，歌名直接取文件名，保证每轮看到的行文字一致
        val title = "track-%04d".format(index + 1)
        // 本地歌按文件路径去重，每首歌用符号链接拿到独立路径（应用沙箱禁止硬链接），不额外占空间
        val track = File(mediaDir, "$title.wav")
        if (!track.exists()) Os.symlink(audio.absolutePath, track.absolutePath)
        SongItem(
            id = id,
            name = title,
            artist = "Neri Bench Artist ${index % 37}",
            album = "Neri Bench Album ${index % 53}",
            albumId = 0L,
            durationMs = TONE_SECONDS * 1_000L,
            coverUrl = covers[index % COVER_COUNT].absolutePath,
            mediaUri = track.absolutePath,
            matchedLyric = lyricFor(title),
            originalLyric = lyricFor(title),
            originalName = title,
            originalCoverUrl = covers[index % COVER_COUNT].absolutePath,
            localFileName = track.name,
            localFilePath = track.absolutePath,
            channelId = "local",
            audioId = id.toString(),
            addedAt = index.toLong()
        )
    }
    repository.createPlaylistWithPreparedSongs(BENCHMARK_PLAYLIST_NAME, songs)
}

private fun lyricFor(title: String): String = buildString {
    repeat(LYRIC_LINES) { line ->
        val totalCentis = line * 50
        append("[%02d:%02d.%02d]".format(totalCentis / 6_000, totalCentis / 100 % 60, totalCentis % 100))
        append(title).append(" line ").append(line + 1).append('\n')
    }
}

/** 先写临时文件再改名：中途失败（比如空间不足）不会在最终路径留下会被当成已生成的残缺文件 */
private fun File.writeAtomically(write: (File) -> Unit) {
    val partial = File(parentFile, "$name.partial")
    partial.delete()
    write(partial)
    check(partial.renameTo(this)) { "cannot move ${partial.name} into place" }
}

private fun writeTone(file: File) {
    val samples = TONE_SECONDS * SAMPLE_RATE
    val dataBytes = TONE_DATA_BYTES
    DataOutputStream(file.outputStream().buffered()).use { out ->
        out.writeBytes("RIFF")
        out.writeIntLe(WAV_HEADER_BYTES - 8 + dataBytes)
        out.writeBytes("WAVEfmt ")
        out.writeIntLe(16)
        out.writeShortLe(1)
        out.writeShortLe(1)
        out.writeIntLe(SAMPLE_RATE)
        out.writeIntLe(SAMPLE_RATE * 2)
        out.writeShortLe(2)
        out.writeShortLe(16)
        out.writeBytes("data")
        out.writeIntLe(dataBytes)
        repeat(samples) { index ->
            val value = (sin(2 * PI * 440 * index / SAMPLE_RATE) * 3_000).toInt()
            out.writeShortLe(value)
        }
    }
}

private fun writeCover(file: File, index: Int) {
    val bitmap = Bitmap.createBitmap(COVER_SIZE_PX, COVER_SIZE_PX, Bitmap.Config.ARGB_8888)
    val hue = index * 360f / COVER_COUNT
    val start = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.7f, 0.9f))
    val end = android.graphics.Color.HSVToColor(floatArrayOf((hue + 120f) % 360f, 0.8f, 0.4f))
    Canvas(bitmap).drawRect(
        0f,
        0f,
        COVER_SIZE_PX.toFloat(),
        COVER_SIZE_PX.toFloat(),
        Paint().apply {
            shader = LinearGradient(
                0f,
                0f,
                COVER_SIZE_PX.toFloat(),
                COVER_SIZE_PX.toFloat(),
                start,
                end,
                Shader.TileMode.CLAMP
            )
        }
    )
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
}

private fun DataOutputStream.writeIntLe(value: Int) {
    write(value and 0xFF)
    write(value shr 8 and 0xFF)
    write(value shr 16 and 0xFF)
    write(value shr 24 and 0xFF)
}

private fun DataOutputStream.writeShortLe(value: Int) {
    write(value and 0xFF)
    write(value shr 8 and 0xFF)
}
