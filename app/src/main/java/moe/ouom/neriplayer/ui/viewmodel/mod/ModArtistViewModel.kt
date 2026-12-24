package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModArtistPage
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.ui.i18n.UiText

/** [page] 一开始只有名字和头像，取到以后才有简介和下面的内容 */
internal data class ModArtistState(val page: ModArtistPage, val loading: Boolean = true, val error: UiText? = null)

/** 歌手页的头部。下面每个标签里的列表各有自己的 [ModBrowseViewModel] */
internal class ModArtistViewModel(
    private val artist: ModArtist, private val catalog: ModCatalog = AppContainer.mods.catalog
) : ViewModel() {
    private val mutableState = MutableStateFlow(ModArtistState(ModArtistPage(artist)))
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private val owner = ModContentOwner()

    init {
        load()
    }

    /** [from] 见 [moe.ouom.neriplayer.mod.store.InstalledMod.contentOwner] */
    fun show(from: String?) {
        if (!owner.moveTo(from)) return
        mutableState.value = ModArtistState(ModArtistPage(artist))
        load()
    }

    /** [from] 能看的样子。换了账号的那一帧还没轮到 [show]，只留打开时就知道的 */
    fun shownTo(from: String?, now: ModArtistState): ModArtistState = if (owner.differsFrom(from)) ModArtistState(ModArtistPage(artist)) else now

    fun load() {
        job?.cancel()
        mutableState.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            try {
                mutableState.value = ModArtistState(catalog.artist(artist), loading = false)
            } catch (error: IOException) {
                NPLogger.w("ModArtist", "artist page of ${artist.modId} failed", error)
                mutableState.update { it.copy(loading = false, error = modFailureText(error, CoreCommonR.string.mod_browse_failed)) }
            }
        }
    }
}
