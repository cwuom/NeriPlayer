package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Comment
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.comments.podcastCommentSource
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.netease.podcast.neteasePodcastNameOrNull
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.platform.netease.mapping.toSongItem
import moe.ouom.neriplayer.ui.component.comment.CommentSheet
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.playlist.detail.rememberLastPlayedSong
import moe.ouom.neriplayer.ui.screen.server.album.RemoteCollectionAbout
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollection
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollectionScreen
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.util.format.formatPlayCount

/** 一档播客的节目列表。播放、下载、多选和加入歌单都和其他在线歌单一样 */
@Composable
internal fun PodcastDetailScreen(
    opened: NeteasePodcastRadio,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean,
    vm: PodcastDetailViewModel = viewModel(
        key = "netease-podcast:${opened.id}",
        factory = viewModelFactory { initializer { PodcastDetailViewModel(opened) } }
    )
) {
    LaunchedEffect(vm, offlineMode) { vm.enter(offlineMode) }
    // 切到别的标签再回来时，这一页没有销毁，上面不会再问一遍
    LifecycleResumeEffect(vm, offlineMode) {
        vm.resume(offlineMode)
        onPauseOrDispose { }
    }
    val state by vm.uiState.collectAsStateWithLifecycle()
    val programs by vm.programs.collectAsStateWithLifecycle()
    val radio = state.radio
    val songs = remember(programs.items) { programs.items.map { it.toSongItem() } }
    val resumePositions by vm.resumePositions.collectAsStateWithLifecycle()
    val captions = rememberPodcastCaptions(programs.items)
    val resumeText = stringResource(CoreCommonR.string.podcast_resume_at)
    val lastPlayed = rememberLastPlayedSong(songs, toCome = rememberEpisodesToCome(radio.id, programs))
    val key = "netease-podcast:${radio.id}"
    var showComments by rememberSaveable { mutableStateOf(false) }
    val offlineHint = stringResource(CoreCommonR.string.home_section_offline_unavailable)
    RemoteSongCollectionScreen(
        RemoteSongCollection(
            key = key,
            title = radio.name,
            subtitle = "",
            coverUrl = radio.coverUrl,
            songs = songs,
            loading = programs.loading,
            error = programs.error?.asString()
                ?: offlineHint.takeIf { offlineMode && songs.isEmpty() },
            onRetry = vm::retry,
            onLoadMore = if (programs.hasMore && !offlineMode) vm::loadMore else null,
            playsWhole = true,
            onRefresh = { if (offlineMode) AppFeedback.showToast(message = offlineHint) else vm.refresh() },
            shown = ShownPlaylist("netease-podcast", radio.id.toString(), radio.name),
            about = podcastAbout(radio),
            actions = {
                HapticIconButton(enabled = !offlineMode, onClick = { showComments = true }) {
                    Icon(Icons.AutoMirrored.Outlined.Comment, stringResource(AppR.string.comment_title))
                }
                PodcastSubscribeButton(vm, state.subscribed, enabled = !offlineMode && !state.changingSubscription)
            },
            menu = { close ->
                DropdownMenuItem(
                    text = {
                        Text(stringResource(if (state.oldestFirst) CoreCommonR.string.podcast_newest_first else CoreCommonR.string.podcast_oldest_first))
                    },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, null) },
                    enabled = !offlineMode,
                    onClick = { close(); vm.setOldestFirst(!state.oldestFirst) }
                )
            },
            caption = { song -> captions(song.id) },
            hint = { song -> resumePositions[song.id]?.let { resumeText.format(formatDuration(it)) } ?: lastPlayed?.hintFor(song.stableKey()) },
            lastPlayed = lastPlayed
        ),
        onBack, onSongClick, offlineMode
    )
    if (showComments) CommentSheet(remember(radio.id) { podcastCommentSource(radio.id) }, offlineMode, onDismissRequest = { showComments = false })
}

/** 节目是一页页加载的，上次听的那期可能还在后面 */
@Composable
private fun rememberEpisodesToCome(podcastId: Long, programs: PodcastListState<NeteasePodcastProgram>): ((SongItem) -> Boolean)? {
    val opened by AppContainer.playlistUsageRepo.frequentPlaylistsFlow.collectAsStateWithLifecycle()
    val incomplete = programs.hasMore || programs.loading || programs.error != null
    val podcast = if (incomplete) programs.items.firstOrNull()?.radioName else null
    val namesake = remember(opened, podcastId, podcast) { opened.any { it.isNamesakeOf(podcastId, podcast) } }
    return remember(podcast, namesake) { podcast?.takeUnless { namesake }?.let(::episodesOf) }
}

/** 历史里的单集只带着播客的名字，靠它认是不是这一档的。下载的副本不在这个列表里 */
private fun episodesOf(podcast: String): (SongItem) -> Boolean =
    { it.neteasePodcastNameOrNull() == podcast && it.mediaUri.isNullOrBlank() }

/** 打开过同名的另一档播客。这时光看名字分不清是谁的单集，就只在已经加载的里面找 */
internal fun UsageEntry.isNamesakeOf(podcastId: Long, podcast: String?): Boolean =
    source == PlaylistUsageRepository.SOURCE_NETEASE_PODCAST && id != podcastId && name == podcast

@Composable
private fun PodcastSubscribeButton(vm: PodcastDetailViewModel, subscribed: Boolean, enabled: Boolean) {
    val resources = LocalResources.current
    HapticIconButton(
        enabled = enabled,
        onClick = {
            vm.toggleSubscription(
                onSignedOut = { AppFeedback.showToast(message = resources.getString(CoreCommonR.string.netease_cloud_login_required)) },
                onFailed = { AppFeedback.showToast(message = it.resolve(resources)) }
            )
        }
    ) {
        Icon(
            if (subscribed) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            stringResource(if (subscribed) CoreCommonR.string.podcast_unsubscribe else CoreCommonR.string.podcast_subscribe)
        )
    }
}

@Composable
private fun podcastAbout(radio: NeteasePodcastRadio): RemoteCollectionAbout {
    val context = LocalContext.current
    val subscribers = radio.subCount.takeIf { it > 0L }?.let { formatPlayCount(context, it) }
    val spoken = subscribers?.let { stringResource(CoreCommonR.string.podcast_subscriber_count, it) }
    val episodes = podcastEpisodeCount(radio.programCount)
    return remember(radio, subscribers, spoken, episodes) {
        val meta = listOfNotNull(
            radio.creatorName.ifBlank { null }?.let { PlaylistHeroMeta(it, Icons.Rounded.Person) },
            subscribers?.let { PlaylistHeroMeta(it, Icons.Rounded.Group, spoken) },
            radio.category.ifBlank { null }?.let { PlaylistHeroMeta(it) }
        )
        RemoteCollectionAbout(meta, radio.description, radio.programCount, summary = episodes)
    }
}
