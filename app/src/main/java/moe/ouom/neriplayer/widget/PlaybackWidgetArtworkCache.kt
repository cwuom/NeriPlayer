package moe.ouom.neriplayer.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val ARTWORK_FILE_NAME = "playback_widget_artwork.png"
private const val ARTWORK_TEMP_FILE_NAME = "playback_widget_artwork.tmp"

/**
 * 播放服务没有运行时小组件用的封面
 *
 * 封面在换歌时更新，压缩成 PNG 再写盘在慢手机上要几十毫秒，所以放到后台按次序做。
 * 还没写完时直接给内存里的那张。旧文件在换歌时就删掉：万一进程在写完前退出，
 * 小组件只会缺封面，不会给新歌配上一首的封面
 */
internal class PlaybackWidgetArtworkCache(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)),
    private val compress: (Bitmap, OutputStream) -> Boolean = { cover, output ->
        cover.compress(Bitmap.CompressFormat.PNG, 100, output)
    }
) {
    @Volatile
    private var unwritten: Bitmap? = null

    fun save(context: Context, artwork: Bitmap) {
        val file = File(context.filesDir, ARTWORK_FILE_NAME)
        synchronized(this) {
            unwritten = artwork
            file.delete()
        }
        // 连续换歌时只写最后一张
        scope.launch { if (unwritten === artwork) write(file, artwork) }
    }

    fun read(context: Context): Bitmap? = unwritten ?: runCatching {
        BitmapFactory.decodeFile(File(context.filesDir, ARTWORK_FILE_NAME).absolutePath)
    }.getOrNull()

    private fun write(targetFile: File, artwork: Bitmap) {
        val temporaryFile = File(targetFile.parentFile, ARTWORK_TEMP_FILE_NAME)
        val compressed = runCatching {
            FileOutputStream(temporaryFile).use { output -> compress(artwork, output) }
        }.getOrDefault(false)
        synchronized(this) {
            // 压缩的时候又换了歌，这张已经过时，不能再放到新歌的名下
            if (unwritten === artwork) {
                if (compressed) temporaryFile.renameTo(targetFile)
                unwritten = null
            }
        }
        temporaryFile.delete()
    }
}
