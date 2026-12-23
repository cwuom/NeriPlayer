package moe.ouom.neriplayer.ui.screen.nowplaying.edit

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.local.media.CustomSongCoverStorage
import moe.ouom.neriplayer.data.model.SongItem

/**
 * 这次编辑里选过的封面，每选一张都会在应用目录里存一份
 *
 * 没有交给保存流程的那些不会被任何歌曲引用，编辑器关闭时一并删掉。
 * 换选时先不删：用户还能把封面地址框撤销回上一张
 */
internal class EditSongCoverPicks(
    private val cleanupScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private var context: Context? = null
    private val unsaved = mutableListOf<String>()

    suspend fun importFrom(context: Context, song: SongItem, source: Uri): Uri? {
        val imported = CustomSongCoverStorage.importFromUri(context, song, source) ?: return null
        this.context = context.applicationContext ?: context
        unsaved += imported.toString()
        return imported
    }

    /** 交给保存流程后歌曲可能已经引用它，保存失败或中途取消都不再删 */
    fun keepSubmitted(coverUrl: String) {
        unsaved.removeAll { coverUrl.contains(uniqueName(it)) }
    }

    fun deleteUnsaved() {
        val storageContext = context ?: return
        val references = unsaved.toList()
        unsaved.clear()
        // 编辑器自己的作用域这时正要取消，删除得另外启动
        cleanupScope.launch {
            references.forEach { CustomSongCoverStorage.deletePreparedCover(storageContext, it) }
        }
    }

    /** 文件名里有随机编号，地址被手动改写过也认得出是同一份文件 */
    private fun uniqueName(reference: String): String =
        reference.substringAfterLast('/').substringBeforeLast('.')
}
