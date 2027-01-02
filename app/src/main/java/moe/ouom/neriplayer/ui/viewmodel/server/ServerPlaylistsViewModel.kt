package moe.ouom.neriplayer.ui.viewmodel.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

private const val TAG = "ServerPlaylistsViewModel"

internal data class ServerPlaylistSection(
    val profile: SubsonicProfile,
    val playlists: List<ServerAlbum> = emptyList(),
    val loading: Boolean = false,
    val error: Int? = null
)

/** 每台启用的服务器上的歌单，各取各的；账号由同页的 [ServerExploreViewModel] 读取，这里只跟着变 */
internal class ServerPlaylistsViewModel(
    private val repository: SubsonicRepository = AppContainer.subsonicRepository
) : ViewModel() {
    private val mutableSections = MutableStateFlow<List<ServerPlaylistSection>>(emptyList())
    val sections = mutableSections.asStateFlow()
    private val requests = mutableMapOf<String, Job>()
    private var shown = false
    private var offline = false

    init {
        viewModelScope.launch { repository.accounts.profiles.collect(::follow) }
    }

    /** 每次进入页面都会来一遍，刚取过的由浏览缓存直接给出 */
    fun show(offlineMode: Boolean) {
        shown = true
        offline = offlineMode
        sections.value.forEach { load(it.profile) }
    }

    /** 有没取到的就只找它们，都取到了就全部重新取 */
    fun retry() = sections.value.let { all -> all.filter { it.error != null }.ifEmpty { all } }.forEach { load(it.profile, force = true) }

    private fun follow(profiles: List<SubsonicProfile>) {
        val kept = sections.value.associateBy { it.profile }
        val enabled = profiles.filter { it.enabled }
        (kept.keys - enabled.toSet()).forEach { requests.remove(it.id)?.cancel() }
        mutableSections.value = enabled.map { kept[it] ?: ServerPlaylistSection(it) }
        if (shown) enabled.filter { it !in kept }.forEach { load(it) }
    }

    private fun load(profile: SubsonicProfile, force: Boolean = false) {
        requests.remove(profile.id)?.cancel()
        update(profile) { it.copy(loading = true, error = null) }
        requests[profile.id] = viewModelScope.launch {
            try {
                // 先摆出上次存下的，服务器慢或者连不上时也有歌单可点
                repository.cached(repository.catalogKey(profile.id, ServerLibraryCategory.PLAYLISTS))
                    ?.let { saved -> update(profile) { it.copy(playlists = saved.albums) } }
                if (!offline) {
                    val page = repository.catalog(profile.id, ServerLibraryCategory.PLAYLISTS, force)
                    update(profile) { it.copy(playlists = page.albums) }
                }
                update(profile) { it.copy(loading = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w(TAG, "Server playlists failed: profile=${profile.id}, force=$force", error)
                update(profile) { it.copy(loading = false, error = MusicServerViewModel.userError(error)) }
            }
        }
    }

    private fun update(profile: SubsonicProfile, transform: (ServerPlaylistSection) -> ServerPlaylistSection) =
        mutableSections.update { all -> all.map { if (it.profile == profile) transform(it) else it } }
}
