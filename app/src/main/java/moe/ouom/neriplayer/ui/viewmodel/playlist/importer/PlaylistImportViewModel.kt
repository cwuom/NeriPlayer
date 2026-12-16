package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope

/** 状态都在 [PlaylistImportSession] 和 [PlaylistImportPreview] 里，这里只负责让它们跟着页面的生命周期走 */
internal class PlaylistImportViewModel(application: Application) : AndroidViewModel(application) {
    val session = PlaylistImportSession(viewModelScope, AppPlaylistImportPorts(application))
    val preview = PlaylistImportPreview(viewModelScope, AppImportPreviewEngine(application))

    override fun onCleared() {
        // 离开页面时把暂停的歌接着放
        preview.stop()
    }
}
