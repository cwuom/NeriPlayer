package moe.ouom.neriplayer.ui.screen.nowplaying

import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.SizeTransform
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.material.icons.outlined.CastConnected
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScalePage
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.component.common.PredictiveDismissHandler
import moe.ouom.neriplayer.ui.component.common.rememberPredictiveDismissState
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.isCompactEditSongLandscape
import moe.ouom.neriplayer.ui.viewmodel.NowPlayingViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.screen.host.rememberHostPredictiveBackTransition

private val NowPlayingFeedbackExtraBottomPadding = 24.dp
private val EditSongInfoFeedbackControlClearance = 72.dp

internal class NowPlayingAudioDeviceOwner(
    private val audioManager: AudioManager,
    private val context: Context
) {
    var deviceInfo by mutableStateOf(getCurrentAudioDevice(audioManager, context))
        private set

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }

    private fun refresh() {
        deviceInfo = getCurrentAudioDevice(audioManager, context)
    }

    fun register() {
        audioManager.registerAudioDeviceCallback(callback, null)
    }

    fun unregister() {
        audioManager.unregisterAudioDeviceCallback(callback)
    }
}

@Composable
fun rememberAudioDeviceInfo(): Pair<String, ImageVector> {
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val owner = remember(context, audioManager) { NowPlayingAudioDeviceOwner(audioManager, context) }
    val castState by moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.castStateFlow
        .collectAsStateWithLifecycle()
    DisposableEffect(owner) {
        owner.register()
        onDispose(owner::unregister)
    }
    return resolveDisplayedAudioDeviceInfo(owner.deviceInfo, castState)
}

internal fun resolveDisplayedAudioDeviceInfo(
    localDeviceInfo: Pair<String, ImageVector>,
    castState: moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
): Pair<String, ImageVector> {
    val activeDlnaDevice = castState.activeDevice
    if (castState.isCastingActive && activeDlnaDevice != null) {
        return Pair(activeDlnaDevice.friendlyName, Icons.Outlined.CastConnected)
    }
    return localDeviceInfo
}

fun getCurrentAudioDevice(audioManager: AudioManager, context: Context): Pair<String, ImageVector> {
    val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val bluetooth = findBluetoothAudioDevice(devices)
    return if (bluetooth != null) bluetoothAudioOutput(bluetooth, context)
    else wiredOrSpeakerAudioOutput(devices, context)
}

private fun findBluetoothAudioDevice(devices: Array<AudioDeviceInfo>): AudioDeviceInfo? =
    devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

private fun bluetoothAudioOutput(device: AudioDeviceInfo, context: Context): Pair<String, ImageVector> =
    Pair(readBluetoothDeviceName(device, context), Icons.Default.Headset)

private fun readBluetoothDeviceName(device: AudioDeviceInfo, context: Context): String = try {
    device.productName.toString().ifBlank { context.getString(CoreCommonR.string.nowplaying_bluetooth_device) }
} catch (_: SecurityException) {
    context.getString(CoreCommonR.string.nowplaying_bluetooth_device)
}

private fun wiredOrSpeakerAudioOutput(
    devices: Array<AudioDeviceInfo>,
    context: Context
): Pair<String, ImageVector> {
    val hasWiredHeadset = devices.any {
        it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
    }
    return if (hasWiredHeadset) {
        Pair(context.getString(CoreCommonR.string.nowplaying_wired_headset), Icons.Default.Headset)
    } else {
        Pair(context.getString(CoreCommonR.string.nowplaying_phone_speaker), Icons.Default.SpeakerGroup)
    }
}

internal fun isNeteaseArtistNavigationSource(song: SongItem): Boolean {
    if (shouldRejectNeteaseArtistSource(song)) return false
    if (hasExplicitNeteaseArtistSource(song)) return true
    return !song.isLocalSong() && hasNeteaseArtistHints(song)
}

private fun shouldRejectNeteaseArtistSource(song: SongItem): Boolean {
    return hasForeignArtistChannel(song.channelId) ||
        song.album.startsWith(PlayerManager.BILI_SOURCE_TAG, ignoreCase = true) ||
        isYouTubeMusicSong(song)
}

private fun hasForeignArtistChannel(channelId: String?): Boolean =
    channelId?.trim()?.takeIf(String::isNotBlank)?.equals("netease", ignoreCase = true) == false

private fun hasExplicitNeteaseArtistSource(song: SongItem): Boolean =
    song.channelId.equals("netease", ignoreCase = true) ||
        song.album.startsWith(PlayerManager.NETEASE_SOURCE_TAG, ignoreCase = true) ||
        song.mediaUri?.contains("music.163.com", ignoreCase = true) == true ||
        isManagedNeteaseSong(song)

private fun isManagedNeteaseSong(song: SongItem): Boolean =
    song.id > 0L && listOfNotNull(song.localFileName, song.localFilePath, song.mediaUri)
        .any(::containsManagedNeteaseFilename)

private fun containsManagedNeteaseFilename(reference: String): Boolean =
    reference.contains("netease -", ignoreCase = true) ||
        reference.contains("netease%20-", ignoreCase = true)

private fun hasNeteaseArtistHints(song: SongItem): Boolean =
    hasNamedNeteaseArtist(song) || hasNeteaseCoverHost(song)

private fun hasNamedNeteaseArtist(song: SongItem): Boolean =
    song.neteaseArtists.orEmpty().any(::isNamedNeteaseArtist)

private fun isNamedNeteaseArtist(artist: NeteaseArtistSummary): Boolean =
    artist.id > 0L && artist.name.isNotBlank()

private fun hasNeteaseCoverHost(song: SongItem): Boolean =
    listOfNotNull(song.coverUrl, song.originalCoverUrl, song.customCoverUrl)
        .any { it.contains("music.126.net", ignoreCase = true) }

internal fun isBiliUploaderNavigationSource(song: SongItem): Boolean {
    return song.id > 0L && song.album.startsWith(
        PlayerManager.BILI_SOURCE_TAG,
        ignoreCase = true
    )
}

private fun isYouTubeMusicSource(song: SongItem): Boolean =
    song.channelId.equals("youtubeMusic", ignoreCase = true) || isYouTubeMusicSong(song)

internal fun isYouTubeMusicArtistNavigationSource(song: SongItem): Boolean {
    return song.artist.isNotBlank() && isYouTubeMusicSource(song)
}

/**
 * 「心动模式」「不喜欢这首歌」「歌曲百科」都依赖网易云的数据，B 站与 YouTube 音源下没有意义。
 *
 * 判定只看歌曲自身的来源，不看实际播放地址：网易云歌曲因版权回落到 B 站音源播放时，
 * 歌曲对象仍是网易云的，这三个入口照常显示。
 */
internal fun isNeteaseExclusiveFeatureAvailable(song: SongItem?): Boolean {
    if (song == null) return true
    return isNeteaseExclusiveSource(song)
}

/** 确认是网易云音源才显示：本地文件、服务器歌曲、B 站、YouTube 都没有网易云数据可查。 */
private fun isNeteaseExclusiveSource(song: SongItem): Boolean = song.isNeteaseSource()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NeteaseArtistPickerSheet(
    artists: List<NeteaseArtistSummary>,
    onDismiss: () -> Unit,
    onSelect: (NeteaseArtistSummary) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .bottomSheetScrollGuard()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(CoreCommonR.string.artist_choose_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
            )
            artists.forEach { artist ->
                NeteaseArtistPickerRow(artist, onSelect)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YouTubeMusicCreatorPickerSheet(
    creators: List<YouTubeMusicCreatorSummary>,
    onDismiss: () -> Unit,
    onSelect: (YouTubeMusicCreatorSummary) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .bottomSheetScrollGuard()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(CoreCommonR.string.youtube_creator_choose_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
            )
            creators.forEach { creator ->
                YouTubeCreatorPickerRow(creator, onSelect)
            }
        }
    }
}

@Composable
private fun NeteaseArtistPickerRow(
    artist: NeteaseArtistSummary,
    onSelect: (NeteaseArtistSummary) -> Unit
) {
    ArtistPickerListItem(artist.name, null, Modifier.artistSelectionModifier(artist, onSelect))
}

@Composable
private fun YouTubeCreatorPickerRow(
    creator: YouTubeMusicCreatorSummary,
    onSelect: (YouTubeMusicCreatorSummary) -> Unit
) {
    ArtistPickerListItem(
        creator.title,
        creatorSupportingContent(creator.subtitle),
        Modifier.artistSelectionModifier(creator, onSelect)
    )
}

private fun <T> Modifier.artistSelectionModifier(value: T, onSelect: (T) -> Unit): Modifier =
    clickable { onSelect(value) }

private fun creatorSupportingContent(subtitle: String): (@Composable () -> Unit)? =
    if (subtitle.isBlank()) null else { { Text(subtitle) } }

@Composable
private fun ArtistPickerListItem(
    title: String,
    supportingContent: (@Composable () -> Unit)?,
    modifier: Modifier
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = supportingContent,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier
    )
}

internal enum class MoreOptionsPage {
    MAIN,
    SEARCH,
    LYRIC_BEHAVIOR,
    FONT_SIZE,
    EDIT_INFO,
    BILI_VIDEO_SKIP,
    BILI_CC_SUBTITLE,
    LISTEN_TOGETHER,
    ENCYCLOPEDIA
}

internal fun resolveMoreOptionsInitialPage(startWithLyricBehavior: Boolean): MoreOptionsPage =
    if (startWithLyricBehavior) MoreOptionsPage.LYRIC_BEHAVIOR else MoreOptionsPage.MAIN

internal class MoreOptionsBiliTargetOwner(
    private val resolveTarget: (SongItem) -> BiliVideoSkipTarget?
) {
    private var song: SongItem? = null
    private var generation: Long? = null
    private var target: BiliVideoSkipTarget? = null

    fun resolve(song: SongItem, generation: Long): BiliVideoSkipTarget? {
        if (this.song != song || this.generation != generation) {
            this.song = song
            this.generation = generation
            target = resolveTarget(song)
        }
        return target
    }
}

internal class MoreOptionsSheetOwner(
    private val scope: CoroutineScope,
    private val hide: suspend () -> Unit,
    private val expand: suspend () -> Unit,
    private val initialPage: MoreOptionsPage = MoreOptionsPage.MAIN,
    private val onDismiss: () -> Unit
) {
    val biliTargetOwner = MoreOptionsBiliTargetOwner { song ->
        BiliVideoSkipPlaybackController.activeTargetFor(song)
    }
    var page by mutableStateOf(initialPage)
        private set
    var isDismissing by mutableStateOf(false)
        private set
    var isEditSongSaving by mutableStateOf(false)
        private set
    var isMetadataApplicationBusy by mutableStateOf(false)
        private set
    var sheetImeVisible by mutableStateOf(false)
        private set

    val sheetGesturesEnabled: Boolean
        get() = page != MoreOptionsPage.LISTEN_TOGETHER && !isEditSongSaving && !isMetadataApplicationBusy

    val onBack: () -> Unit = ::back
    val onDismissRequest: () -> Unit = ::dismiss
    val onSavingChanged: (Boolean) -> Unit = ::setEditSaving

    fun open(target: MoreOptionsPage) {
        if (!isEditSongSaving && !isMetadataApplicationBusy) page = target
    }

    /** 返回会回到面板主页；会直接关闭面板或正在保存时为 false，交给弹层自身或保存期间的拦截处理 */
    val canGoBackToMainPage: Boolean
        get() = !isEditSongSaving && !isMetadataApplicationBusy && page != MoreOptionsPage.MAIN &&
            !(page == initialPage && initialPage != MoreOptionsPage.MAIN)

    fun back() {
        if (isEditSongSaving || isMetadataApplicationBusy) return
        if (page == initialPage && initialPage != MoreOptionsPage.MAIN) dismiss()
        else page = MoreOptionsPage.MAIN
    }

    fun setEditSaving(saving: Boolean) {
        isEditSongSaving = saving
    }

    fun setMetadataApplying(applying: Boolean) {
        isMetadataApplicationBusy = applying
    }

    /** 子页转场、保存和关闭过程各自持有返回，其余状态由面板接管关闭手势 */
    val canPredictiveDismiss: Boolean
        get() = !isDismissing && !isEditSongSaving && !isMetadataApplicationBusy && !canGoBackToMainPage

    fun updateSheetImeVisibility(visible: Boolean) {
        sheetImeVisible = visible
    }

    fun windowPresentation(compactLandscape: Boolean): MoreOptionsSheetPresentation =
        resolveMoreOptionsSheetPresentation(page, compactLandscape, sheetImeVisible, sheetGesturesEnabled)

    fun expansionEffect(presentation: MoreOptionsSheetPresentation): suspend CoroutineScope.() -> Unit = {
        if (presentation.expandToFit) expand()
    }

    fun dismiss() = dismiss({})

    fun dismiss(afterHidden: () -> Unit) {
        if (isDismissing || isEditSongSaving || isMetadataApplicationBusy) return
        isDismissing = true
        scope.launch {
            try {
                hide()
                afterHidden()
            } finally {
                try {
                    onDismiss()
                } finally {
                    isDismissing = false
                }
            }
        }
    }
}

internal fun resolveMoreOptionsSong(currentSong: SongItem?, originalSong: SongItem): SongItem =
    currentSong?.takeIf { it.sameIdentityAs(originalSong) } ?: originalSong

@OptIn(ExperimentalMaterial3Api::class)
private class MoreOptionsSheetSession(
    val sheetState: SheetState,
    val owner: MoreOptionsSheetOwner
)

class MoreOptionsLyricContent(
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry>,
    val romanizedLyrics: List<LyricEntry> = emptyList(),
    val hasTranslation: Boolean = true,
    val hasPhonetic: Boolean = false
)

class MoreOptionsFontSettings(
    val page: LyricFontScalePage,
    val scales: LyricFontScales,
    val onChange: (LyricFontScaleTarget, Float) -> Unit
)

class MoreOptionsSheetNavigation(
    val onDismiss: () -> Unit,
    val onShowSongDetails: (SongItem) -> Unit,
    val onEnterAlbum: (AlbumSummary) -> Unit,
    val onNavigateUp: () -> Unit,
    val onShowQualitySwitch: () -> Unit = {},
    val startWithLyricBehavior: Boolean = false,
    val onEnterArtist: (NeteaseArtistSummary) -> Unit = {},
    val onEnterPlaylist: (PlaylistSummary) -> Unit = {},
    /** 百科页「查看全部评论」：先关掉更多面板，再由宿主打开原生评论面板。 */
    val onOpenComments: (CommentSource) -> Unit = {}
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun rememberMoreOptionsSheetSession(
    navigation: MoreOptionsSheetNavigation
): MoreOptionsSheetSession {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    val latestOnDismiss = rememberUpdatedState(navigation.onDismiss)
    return remember(sheetState, coroutineScope) {
        MoreOptionsSheetSession(
            sheetState,
            MoreOptionsSheetOwner(
                coroutineScope, sheetState::hide, sheetState::expand,
                initialPage = resolveMoreOptionsInitialPage(navigation.startWithLyricBehavior)
            ) { latestOnDismiss.value() }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@NonRestartableComposable
fun MoreOptionsSheet(
    viewModel: NowPlayingViewModel,
    originalSong: SongItem,
    queue: List<SongItem>,
    lyricContent: MoreOptionsLyricContent,
    navigation: MoreOptionsSheetNavigation,
    snackbarHostState: SnackbarHostState,
    fontSettings: MoreOptionsFontSettings,
    biliClient: BiliClient,
    currentPlaybackAudioInfo: PlaybackAudioInfo?,
    offlineMode: Boolean
) {
    MoreOptionsSheetContent(
        viewModel, originalSong, queue, lyricContent, navigation,
        snackbarHostState, fontSettings, biliClient, currentPlaybackAudioInfo, offlineMode
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreOptionsSheetContent(
    viewModel: NowPlayingViewModel,
    originalSong: SongItem,
    queue: List<SongItem>,
    lyricContent: MoreOptionsLyricContent,
    navigation: MoreOptionsSheetNavigation,
    snackbarHostState: SnackbarHostState,
    fontSettings: MoreOptionsFontSettings,
    biliClient: BiliClient,
    currentPlaybackAudioInfo: PlaybackAudioInfo?,
    offlineMode: Boolean
) {
    val session = rememberMoreOptionsSheetSession(navigation)
    val currentSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val actualSong = resolveMoreOptionsSong(currentSong, originalSong)
    val isLocalSong = actualSong.isLocalSong()
    val lyricFontScaleTarget = fontSettings.scales.lyricTargetFor(fontSettings.page)
    val translationFontScaleTarget = fontSettings.scales.translationTargetFor(fontSettings.page)
    val currentLyricFontScale = fontSettings.scales.scaleFor(lyricFontScaleTarget)
    val currentTranslationFontScale = fontSettings.scales.scaleFor(translationFontScaleTarget)

    val mainActions = MoreOptionsMainActions(
        session.owner, originalSong, navigation.onShowSongDetails,
        navigation.onShowQualitySwitch, navigation.onEnterAlbum, navigation.onNavigateUp
    )

    MoreOptionsSheetSurface(session.owner, session.sheetState, snackbarHostState) {
        MoreOptionsAnimatedPage(session.owner) { targetState ->
            MoreOptionsPages(
                targetState, session.owner, viewModel, originalSong, actualSong, queue,
                isLocalSong, lyricContent.lyrics, lyricContent.translatedLyrics,
                lyricContent.romanizedLyrics, lyricContent.hasTranslation,
                lyricContent.hasPhonetic, currentLyricFontScale,
                currentTranslationFontScale, lyricFontScaleTarget, translationFontScaleTarget,
                fontSettings.onChange, biliClient, currentPlaybackAudioInfo, snackbarHostState,
                offlineMode, mainActions, navigation
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MoreOptionsSheetSurface(
    owner: MoreOptionsSheetOwner,
    sheetState: SheetState,
    snackbarHostState: SnackbarHostState,
    content: @Composable () -> Unit
) {
    val predictiveDismissState = rememberPredictiveDismissState()
    var sheetSize by remember { mutableStateOf(IntSize.Zero) }
    val presentation = owner.windowPresentation(isCompactEditSongLandscape())
    LaunchedEffect(presentation.expandToFit, sheetState, block = owner.expansionEffect(presentation))
    ModalBottomSheet(
        onDismissRequest = owner.onDismissRequest,
        modifier = Modifier.onSizeChanged { sheetSize = it }
            .moreOptionsSheetPredictiveBack(predictiveDismissState, sheetState),
        sheetState = sheetState,
        sheetGesturesEnabled = presentation.gesturesEnabled,
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.surface,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false)
    ) {
        // Sheet 使用独立窗口，键盘可见性应从它自己的 composition 读取
        val imeVisible = WindowInsets.isImeVisible
        SideEffect { owner.updateSheetImeVisibility(imeVisible) }
        // 回弹使用独立作用域，避免运行时 Material 在已取消的手势协程中继续动画
        PredictiveDismissHandler(
            state = predictiveDismissState,
            enabled = sheetState.isVisible && owner.canPredictiveDismiss,
            onDismiss = owner.onDismissRequest
        )
        MoreOptionsBackHandlers(owner)
        MoreOptionsSheetPredictiveContent(
            state = predictiveDismissState,
            containerSize = sheetSize,
            sheetState = sheetState,
            showDragHandle = presentation.showDragHandle,
            onDismissRequest = owner.onDismissRequest
        ) {
            MoreOptionsSheetBody(owner.page, snackbarHostState, content)
        }
    }
}

internal data class MoreOptionsSheetPresentation(
    val expandToFit: Boolean,
    val showDragHandle: Boolean,
    val gesturesEnabled: Boolean
)

internal fun resolveMoreOptionsSheetPresentation(
    page: MoreOptionsPage,
    compactLandscape: Boolean,
    imeVisible: Boolean,
    ownerGesturesEnabled: Boolean
): MoreOptionsSheetPresentation {
    val compactEditSheet = isCompactMoreOptionsEditSheet(page, compactLandscape)
    return MoreOptionsSheetPresentation(
        expandToFit = compactEditSheet,
        // 百科页自带勾柄（它需要在半屏/全屏之间拖拽），避免出现两个勾柄。
        showDragHandle = !shouldHideCompactEditSongHandle(compactEditSheet, imeVisible) &&
            page != MoreOptionsPage.ENCYCLOPEDIA,
        gesturesEnabled = ownerGesturesEnabled && !compactEditSheet
    )
}

internal fun isCompactMoreOptionsEditSheet(page: MoreOptionsPage, compactLandscape: Boolean): Boolean =
    compactLandscape && page == MoreOptionsPage.EDIT_INFO

internal fun shouldHideCompactEditSongHandle(compactEditSheet: Boolean, imeVisible: Boolean): Boolean =
    compactEditSheet && imeVisible

/**
 * 子页返回主页由 [MoreOptionsAnimatedPage] 的可拖动转场处理，关闭面板由独立的预测性返回处理器接管；
 * 保存与应用歌曲信息期间吞掉返回，避免面板被收起
 */
@Composable
private fun MoreOptionsBackHandlers(owner: MoreOptionsSheetOwner) {
    BackHandler(enabled = owner.isEditSongSaving || owner.isMetadataApplicationBusy) {}
}

@Composable
private fun MoreOptionsSheetBody(
    page: MoreOptionsPage,
    snackbarHostState: SnackbarHostState,
    content: @Composable () -> Unit
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        content()
        MoreOptionsFeedbackHost(page, snackbarHostState)
    }
}

@Composable
private fun BoxScope.MoreOptionsFeedbackHost(page: MoreOptionsPage, snackbarHostState: SnackbarHostState) {
    NeriOverlaySnackbarHost(
        hostState = snackbarHostState,
        bottomPadding = LocalMiniPlayerHeight.current + NowPlayingFeedbackExtraBottomPadding +
            if (page == MoreOptionsPage.EDIT_INFO) EditSongInfoFeedbackControlClearance else 0.dp
    )
}

@Composable
internal fun MoreOptionsAnimatedPage(
    owner: MoreOptionsSheetOwner,
    content: @Composable (MoreOptionsPage) -> Unit
) {
    val pageTransition = rememberHostPredictiveBackTransition(
        targetState = owner.page,
        backEnabled = owner.canGoBackToMainPage,
        backTargetState = MoreOptionsPage.MAIN,
        onBack = { owner.back() },
        label = "more_options_sheet_content"
    )
    val clean = NeriDesign.isClean
    val materialOffsetPx = with(LocalDensity.current) { MoreOptionsSharedAxisOffset.roundToPx() }
    pageTransition.AnimatedContent(
        transitionSpec = {
            // 共享 X 轴: 进入子页向左推进, 返回主页向右退回; 面板高度同步平滑变化
            val direction = if (targetState == MoreOptionsPage.MAIN) -1 else 1
            val offset: (Int) -> Int = { fullWidth ->
                if (clean) fullWidth / 4 else materialOffsetPx
            }
            val enter = slideInHorizontally(
                tween(MoreOptionsPageDurationMs, easing = NeriMotion.EmphasizedDecelerate)
            ) { direction * offset(it) } + fadeIn(tween(210, delayMillis = 90))
            val exit = slideOutHorizontally(
                tween(MoreOptionsPageDurationMs, easing = NeriMotion.EmphasizedAccelerateSoft)
            ) { -direction * offset(it) } + fadeOut(tween(90))
            (enter togetherWith exit).using(
                SizeTransform(clip = true) { _, _ ->
                    tween(MoreOptionsPageDurationMs, easing = NeriMotion.Emphasized)
                }
            )
        },
        content = { targetState -> content(targetState) }
    )
}

private val MoreOptionsSharedAxisOffset = 48.dp
private const val MoreOptionsPageDurationMs = 320
