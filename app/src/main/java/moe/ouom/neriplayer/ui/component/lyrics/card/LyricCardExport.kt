package moe.ouom.neriplayer.ui.component.lyrics.card

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.util.media.buildRemoteSongShareUrl

private const val LyricShareCardCacheDir = "lyric_share_cards"
private const val LyricShareCardCacheMaxFiles = 8
private const val LyricShareCardCacheMinAgeMs = 5 * 60 * 1000L

/** 把画好的歌词图片连同歌名和链接交给系统分享。 */
internal suspend fun shareLyricCard(context: Context, card: Bitmap, song: SongItem, queue: List<SongItem>, mods: AppMods?) {
    val file = withContext(Dispatchers.IO) { saveLyricShareCard(context.applicationContext, card, song) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, buildLyricCardShareText(song, queue, mods))
        putExtra(Intent.EXTRA_TITLE, song.displayName())
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newUri(context.contentResolver, file.name, uri)
    }
    context.startActivityOrShowUnavailable(Intent.createChooser(sendIntent, null))
}

private suspend fun buildLyricCardShareText(song: SongItem, queue: List<SongItem>, mods: AppMods?): String {
    val titleLine = "${song.displayName()} - ${song.displayArtist()}"
    if (song.isLocalSong()) return titleLine
    val shareUrl = buildRemoteSongShareUrl(song, queue)
    val text = if (shareUrl.isNullOrBlank()) titleLine else "$titleLine\n$shareUrl"
    return mods?.playback?.sharedText(song, text, shareUrl) ?: text
}

private fun saveLyricShareCard(context: Context, bitmap: Bitmap, song: SongItem): File {
    val dir = File(context.cacheDir, LyricShareCardCacheDir).apply {
        if (!exists()) mkdirs()
    }
    val file = File(dir, "neriplayer-lyrics-${song.id}-${System.currentTimeMillis()}.png")
    file.outputStream().use { output ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
    }
    lyricShareCardFilesToDelete(
        files = dir.listFiles()?.toList().orEmpty(),
        nowMs = System.currentTimeMillis()
    ).forEach { it.delete() }
    return file
}

internal fun lyricShareCardFilesToDelete(
    files: List<File>,
    nowMs: Long,
    maxFiles: Int = LyricShareCardCacheMaxFiles,
    minAgeMs: Long = LyricShareCardCacheMinAgeMs
): List<File> {
    require(maxFiles >= 0) { "Maximum cached lyric cards must not be negative" }
    require(minAgeMs >= 0L) { "Minimum lyric card cache age must not be negative" }
    return files
        .sortedByDescending { it.lastModified() }
        .drop(maxFiles)
        .filter { file -> nowMs - file.lastModified() >= minAgeMs }
}
