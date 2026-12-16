package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope

/** 状态都在 [PlaylistImportSession] 里，这里只负责让它跟着页面的生命周期走 */
internal class PlaylistImportViewModel(application: Application) : AndroidViewModel(application) {
    val session = PlaylistImportSession(viewModelScope, AppPlaylistImportPorts(application))
}
