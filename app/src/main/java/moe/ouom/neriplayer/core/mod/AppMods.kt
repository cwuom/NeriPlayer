package moe.ouom.neriplayer.core.mod

import android.app.Application
import android.content.Context
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.mod.data.appModUserData
import moe.ouom.neriplayer.core.mod.signal.askWhilePlaying
import moe.ouom.neriplayer.core.mod.signal.currentNetwork
import moe.ouom.neriplayer.core.mod.signal.followSignals
import moe.ouom.neriplayer.core.mod.source.ModSourceActions
import moe.ouom.neriplayer.core.mod.source.ModStationControl
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.chain.AudioChain
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.LxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModPlaylistEdits
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork
import moe.ouom.neriplayer.mod.createModAuthoring
import moe.ouom.neriplayer.mod.createModDrafts
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.keepModCrashClues
import moe.ouom.neriplayer.mod.openModCrashClues
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.workshop.ModProposal
import moe.ouom.neriplayer.mod.workshop.ModWorkshop
import moe.ouom.neriplayer.mod.workshop.WorkshopRefusal
import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.playback.visual.mod.AppModStage
import moe.ouom.neriplayer.ui.viewmodel.mod.modActionFailure
import moe.ouom.neriplayer.ui.viewmodel.mod.modFailureText
import okhttp3.OkHttpClient

/**
 * 应用里唯一的一套模组系统
 *
 * [media] 要装进共用的网络客户端，早于其他部分创建，所以由外部传入
 */
class AppMods internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    platforms: LxPlatforms,
    accounts: List<AppModPlatform>,
    media: ModMedia
) {
    private val httpClient = OkHttpClient.Builder().dns(NetworkDns).proxySelector(DynamicProxySelector).build()
    val scripts = ModScriptLoader(context, httpClient)
    internal val screen = AppModScreen(context)
    private val visibility = AppVisibility(context.applicationContext as Application)
    val manager: ModManager = createModManager(
        context,
        scope,
        ModHost(
            appVersion = BuildConfig.VERSION_NAME,
            language = { appLanguageTag(context) },
            services = ModHostServices(
                PlayerModPlayer, PlaylistModLibrary(context, ::syncedSources), screen, AppModPlatforms(context, accounts),
                appModUserData(context, screen, accounts), AppModDevice(context, scope),
                AppModLive(
                    visibility.visible, DlnaCastManager::isCastingActive, LiveSound.state, PlayerManager.playbackPositionFlow::value,
                    speed = { PlayerManager.playbackSoundStateFlow.value.speed }
                ),
                AudioChain::status, ModStationControl { sources.station }
            ),
            vault = EncryptedModSessionVault(context),
            httpClient = httpClient,
            tunnelled = { isVpnActive(context) },
            ports = AppModPorts(context)
        )
    )
    val audio = ModAudio(manager, platforms, media, network = { currentNetwork(context).id })
    val catalog = ModCatalog(manager, platforms)
    private val mutableEdited = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** 刚改过歌单的模组，正在看歌单列表或者那个歌单的页面据此重新取一次 */
    internal val editedPlaylists = mutableEdited.asSharedFlow()
    internal val playlists =
        ModPlaylistKeeper(context, manager, catalog, ModPlaylistEdits(manager, catalog), screen, onCreated = mutableEdited::emit)
    val sources = ModSourceActions(context, scope, manager)
    val lists = ModLists(manager)
    val playback = ModPlayback(manager, screen::refused)

    /** 写模组用的资料、没写完的草稿和试运行，编辑器与连进来的 AI 工具共用 */
    val authoring = createModAuthoring(context) { appLanguageTag(context) }
    val drafts = createModDrafts(context)
    val trials = ModTrials(manager, AppModStage(context, manager))
    val workshop = ModWorkshop(manager, authoring, trials)

    /** 只读一份索引。没有安装模组时这里就结束了，不会启动隔离进程 */
    fun start() {
        openModCrashClues(context)
        scope.launch(Dispatchers.IO) { manager.load() }
        scope.launch { reportPlayerEvents(manager, sources.plays) }
        scope.launch { sources.keepLikes(visibility.visible) }
        scope.launch { manager.keepTasks() }
        scope.launch { manager.keepServers() }
        scope.launch { manager.keepListening() }
        scope.launch { followPlaybackHooks(manager, playback, ::playlistFlow) }
        scope.launch(Dispatchers.IO) { keepModCrashClues(context) }
        scope.launch(Dispatchers.Main) {
            // 换下来的那条要再响多久、装没装上，这里都不知道，所以用过音效的一直算在内
            followSound(manager.sound.plan.map { it.chain }, { ModCrashWatch.join(ModWork.Sound, it.owners) }, AudioChain::publish)
        }
        scope.launch { followSignals(manager, context) }
        scope.launch { askWhilePlaying(manager, playback) }
    }

    /** 模组系统创建好以后才会问 */
    private fun syncedSources(): Set<String> = sources.withSyncedLikes()

    /** 最近播放要不要记下这首。没有模组过问时当场就记，有的话边等边放，不挡着下一首 */
    internal fun remember(song: SongItem, history: PlayHistoryRepository) {
        if (!manager.hooks.isActive(ModHook.RecordHistory)) return history.record(song)
        // 长音频边放边记位置，没有回答之前也不能先替它记下
        val play = history.withhold(song)
        // 回答有快有慢，按开始放的时间记，先放的才不会排到后放的前面
        val startedAt = System.currentTimeMillis()
        scope.launch { if (playback.mayRemember(song)) withContext(Dispatchers.Main) { history.record(song, startedAt, play) } }
    }

    internal fun nameOf(modId: String): String = manager.find(modId)?.manifest?.name.orEmpty()

    /** 用户点了提示旁边的按钮。提示这时已经关了，打开网页前还要再问一句，所以由应用来等 */
    internal fun follow(action: ModAction) {
        scope.launch { screen.follow(action, nameOf(action.modId)) }
    }

    private fun playlistFlow() = LocalPlaylistRepository.getInstance(context).playlists.map { playlists ->
        PlaylistSnapshot(playlists, playlists.firstOrNull { FavoritesPlaylist.isSystemPlaylist(it, context) }?.songs.orEmpty())
    }

    /** 用户同意了 AI 工具交上来的模组。安装期间页面可能已经关掉，所以不跟着页面走 */
    fun approve(proposal: ModProposal, grants: Set<ModPermission>) {
        scope.launch {
            val strings = LanguageManager.applyLanguage(context)
            val message = try {
                strings.getString(CoreCommonR.string.mod_proposal_installed, workshop.approve(proposal, grants).manifest.name)
            } catch (refusal: WorkshopRefusal) {
                NPLogger.w("AppMods", "proposal was withdrawn", refusal)
                strings.getString(CoreCommonR.string.mod_proposal_withdrawn)
            } catch (error: IOException) {
                NPLogger.w("AppMods", "proposal could not be installed", error)
                modFailureText(error, CoreCommonR.string.mod_load_failed).resolve(strings.resources)
            }
            // 底部的提示条会被全屏播放页盖住，这里的几处都浮在最上层
            AppFeedback.showToast(message = message)
        }
    }

    /** 菜单动作可能要联网，页面关掉后也继续执行；失败时说明是哪个模组 */
    fun runMenuItem(modId: String, itemId: String, song: SongItem) = act(modId, "menu item $itemId") {
        manager.runMenuItem(modId, itemId, song)
    }

    /** 几首歌、歌单、专辑和歌手的菜单 */
    fun runMenuItem(modId: String, itemId: String, subject: ModSubject) = act(modId, "menu item $itemId") {
        manager.runMenuItem(modId, itemId, subject)
    }

    /** 接手的那个模组没做成时告诉用户，只是想知道的不用 */
    internal fun onGesture(spot: GestureSpot, owner: String?, listeners: List<String>, direction: String?) {
        if (owner != null) act(owner, "gesture ${spot.handler}") { manager.runGesture(owner, spot, direction) }
        listeners.forEach { scope.launch { manager.reportGesture(it, spot) } }
    }

    fun pressSetting(modId: String, key: String) = act(modId, "button $key") { manager.pressSetting(modId, key) }

    /** 换掉模组端口的密钥，成功以后调用 [onDone] */
    fun renewServerKey(modId: String, onDone: () -> Unit) = act(modId, "renewing the key") {
        manager.servers.renewKey(modId)
        onDone()
    }

    /** 顶栏上没有写页面的按钮，点了以后做什么由脚本决定。[subject] 是按钮所在的歌单、专辑或歌手 */
    fun pressBar(modId: String, id: String, subject: ModSubject? = null) = act(modId, "bar button $id") { manager.pressBar(modId, id, subject) }

    fun openPage(modId: String, target: ModPageTarget, subject: ModSubject? = null) = screen.openPage(modId, manager.pageFor(target, subject))

    /** 用户点了模组写在文字里的链接。和脚本自己打开网页要一样的权限，也先给用户看网址 */
    fun openLink(modId: String, url: String) = act(modId, "link") {
        val mod = manager.find(modId) ?: return@act
        if (!mod.isGranted(ModPermission.Share)) throw ModDeniedException(ModPermission.Share, "a link in a page needs ui.share")
        screen.open(mod.manifest.name, url)
    }

    internal fun editPlaylists(modId: String, edit: suspend ModPlaylistKeeper.() -> String?) = act(modId, "playlist edit") {
        playlists.edit()?.let {
            AppFeedback.showToast(message = it)
            mutableEdited.emit(modId)
        }
    }

    /** 改的是平台账号里的歌单，应用里收藏过的也跟着换名字 */
    internal fun renamePlaylist(playlist: ModPlaylist, onRenamed: (ModPlaylist) -> Unit) = act(playlist.modId, "playlist edit") {
        val renamed = playlists.rename(playlist) ?: return@act
        withContext(Dispatchers.Main) { onRenamed(renamed) }
        sources.saves.refresh(ModTarget.of(renamed))
        mutableEdited.emit(playlist.modId)
    }

    internal fun deletePlaylist(playlist: ModPlaylist, onDeleted: () -> Unit) = act(playlist.modId, "playlist edit") {
        val message = playlists.delete(playlist)
        // 先离开这一页，不然它会去取一个已经没有了的歌单
        withContext(Dispatchers.Main) { onDeleted() }
        AppFeedback.showToast(message = message)
        sources.saves.forget(ModTarget.of(playlist))
        mutableEdited.emit(playlist.modId)
    }

    /** 模组没能做成时说出是哪个模组 */
    internal fun act(modId: String, what: String, action: suspend () -> Unit): Job =
        scope.launch {
            try {
                action()
            } catch (error: IOException) {
                NPLogger.w("AppMods", "$what of $modId failed", error)
                manager.logs.append(modId, 'e', "$what failed: ${error.message.orEmpty()}")
                val name = manager.find(modId)?.manifest?.name.orEmpty()
                modActionFailure(error, name, LanguageManager.applyLanguage(context).resources)?.let { AppFeedback.showToast(message = it) }
            }
        }
}

/** 音效在应用自己的进程里跑。[noted] 说没能记下是谁的时候先不用，它要是把应用弄崩，就没人说得出是谁了。过一阵子再试 */
internal suspend fun followSound(
    chains: Flow<AudioChainPlan?>, noted: suspend (AudioChainPlan) -> Boolean, publish: (AudioChainPlan?) -> Unit
) = chains.collectLatest { chain ->
    while (chain != null && !noted(chain)) {
        publish(null)
        delay(SOUND_RETRY_MILLIS)
    }
    publish(chain)
}

private const val SOUND_RETRY_MILLIS = 30_000L

/** 模组看到的语言与界面一致；跟随系统时给出系统语言 */
private fun appLanguageTag(context: Context): String =
    LanguageManager.getCurrentLanguage(context).code.ifEmpty { Locale.getDefault().toLanguageTag() }
