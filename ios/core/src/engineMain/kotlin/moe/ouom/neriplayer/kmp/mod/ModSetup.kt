package moe.ouom.neriplayer.kmp.mod

import java.io.File
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.isTunnelled
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.ModNetwork
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModFiles
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.broker.ModRadioPlayer
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.source.ModLikes
import moe.ouom.neriplayer.mod.source.ModPlays
import moe.ouom.neriplayer.mod.source.ModSync
import moe.ouom.neriplayer.mod.source.syncs

/** 把应用里现成的能力接到模组系统上。这里不读盘也不启动任何模组，等 [Mods.start] */
internal fun createMods(
    config: ModsConfig, vault: CredentialVault, scope: CoroutineScope, main: CoroutineDispatcher, player: PlayerController, dislikes: PlaybackDislikes, library: LibraryStore,
    listening: ListeningStore, collections: CollectionStore,
    insights: SongInsights, netease: NeteaseApi, lyricTexts: suspend (Song) -> LyricTexts, edits: LibraryEdits, accounts: (SongBridge) -> List<HostAccount>
): Mods {
    val work = scope + Dispatchers.Default
    val songs = SongBridge(library, edits::dressed)
    val now = { Clock.System.now().toEpochMilliseconds() }
    val ui = CoroutineScope(SupervisorJob() + main)
    val screen = HostScreen(main, ui, now) { action -> work.launch { action() } }
    val ports = HostPorts()
    val ears = ModEars(screen, player, work, ui)
    val effects = ModEffects(ui)
    val host = HostPlayer(player, songs, main, lyricTexts)
    // 模组的请求和应用自己的登录信息分开，这个客户端里没有任何 Cookie
    val client = TrafficCount.client(TrafficSource.MODS).build()
    val platforms = accounts(songs)
    val readAsset = { name: String -> File(config.assetsPath, name).readBytes().decodeToString() }
    lateinit var manager: ModManager
    lateinit var radio: ModRadioStation
    fun syncedSources() = manager.mods.value.filter { it.syncs(ModSync.Likes) }.mapTo(HashSet()) { it.id }
    manager = createModManager(
        work,
        ModHost(
            appVersion = config.appVersion,
            language = { config.language },
            services = ModHostServices(
                host, HostLibrary(library, songs, edits) { syncedSources() }, screen,
                HostPlatforms(platforms), hostUserData(screen, songs, library, listening, collections, platforms, now), HostDevice(screen),
                ears.live, effects, HostRadio { radio.scripted }
            ),
            vault = KeychainModSessions(vault),
            httpClient = client,
            directory = File(config.homePath),
            readAsset = readAsset,
            installStamp = config.installStamp,
            tunnelled = ::isTunnelled,
            ports = ports
        )
    )
    val media = ModMedia(::isTunnelled)
    val lxPlatforms = HostLxPlatforms(songs, netease)
    val facts = ModDeviceFacts(ui)
    val audio = ModAudio(manager, lxPlatforms, media, network = { facts.network.value?.network?.id })
    val catalog = ModCatalog(manager, lxPlatforms)
    val files = ModFiles(manager, media, Dispatchers.IO)
    effects.connect(manager)
    val playback = ModPlayback(manager, screen::refused)
    val onCellular = { facts.network.value?.network == ModNetwork.Cellular }
    val sounds = ModSounds(audio, files, songs, now) { if (onCellular()) ModQualityUse.Cellular else ModQualityUse.Stream }
    host.limitOf = sounds::limit
    val lines = ModLyricLines(manager, player, songs, main, ui)
    val questions = HostQuestions(manager, playback, player, songs, lines, facts, main, dislikes)
    val deeds = ModSourceDeeds(manager, songs, screen, sounds, work, ui) { place ->
        val current = if (onCellular()) ModQualityPlace.CELLULAR else ModQualityPlace.WIFI
        if (place == current) ui.launch { player.qualityChanged(Platform.MOD) }
    }
    radio = ModRadioStation(manager, songs, player, dislikes, ui) { modId, error -> deeds.failed(modId, "radio", error, error.stationNotice) }
    val likes = ModLikes(manager, HostFavorites(library, songs, edits), now) { modId, error -> deeds.failed(modId, "like", error, ModNoticeKind.NOT_LIKED) }
    val authoring = ModAuthoring(readAsset) { config.language }
    return Mods(
        manager, File(config.homePath), screen, ScriptLoader(client), songs, sounds, catalog, files, ModLyricEdits(manager, audio, songs), lines,
        ModDownloads(playback, songs), playback, questions, facts, ModVisuals(manager, ui, ModWording(config.textsPath), config.language), effects, ears, deeds, radio,
        authoring::manual, authoring::editorFiles, ports, work, ui
    ) {
        // 播放器只在主线程上碰
        ui.launch { player.gate = HostGate(playback, songs, screen, facts, sounds::limit) }
        ears.start()
        work.launch { HostHooks(manager, playback, player, host, songs, library, insights, lines, main, ModPlays(manager), dislikes).follow() }
        work.launch { likes.keep(player.state.map { it.song }.distinctUntilChangedBy { it?.key }.map { it?.let(songs::item) }, screen.isShown) }
        work.launch { followNotes(player, sounds, screen) { manager.find(it)?.manifest?.name.orEmpty() } }
        work.launch { questions.follow() }
        work.launch { HostSignals(manager, player, songs, screen, facts, sounds::limit).follow() }
    }
}

/** 电台要用到模组系统，比它晚建好，用到时才去取 */
private class HostRadio(private val radio: () -> ModRadioPlayer) : ModRadioPlayer {
    override suspend fun start(modId: String, song: SongItem?) = radio().start(modId, song)
    override suspend fun stop(modId: String) = radio().stop(modId)
    override suspend fun phase(modId: String) = radio().phase(modId)
}

/**
 * 来源在放一首歌时说的话，真的开始放它时才说，提前备好的下一首不算
 *
 * 地址到期换新的、拖动进度都会让流变一次，话没有变就不用再说
 */
private suspend fun followNotes(player: PlayerController, sounds: ModSounds, screen: HostScreen, nameOf: (String) -> String) =
    player.state.filter { it.song == null || it.stream != null }.map { it.song }.distinctUntilChangedBy { song -> song?.let { it.key to sounds.note(it)?.text } }
        .filterNotNull().collect { song ->
            val note = sounds.note(song) ?: return@collect
            screen.say(ModNotice(ModNoticeKind.FROM_SOURCE, nameOf(song.modRef?.modId.orEmpty()), note.text, follow = note.follow))
        }
