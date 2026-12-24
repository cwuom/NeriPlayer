package moe.ouom.neriplayer.kmp.mod

import java.io.File
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.isTunnelled
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModFiles
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.hook.ModPlayback
import okhttp3.OkHttpClient

/** 把应用里现成的能力接到模组系统上。这里不读盘也不启动任何模组，等 [Mods.start] */
internal fun createMods(
    config: ModsConfig, vault: CredentialVault, scope: CoroutineScope, main: CoroutineDispatcher, player: PlayerController, library: LibraryStore,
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
    val client = OkHttpClient.Builder().build()
    val platforms = accounts(songs)
    val readAsset = { name: String -> File(config.assetsPath, name).readBytes().decodeToString() }
    val manager = createModManager(
        work,
        ModHost(
            appVersion = config.appVersion,
            language = { config.language },
            services = ModHostServices(
                host, HostLibrary(library, songs, edits), screen,
                HostPlatforms(platforms), hostUserData(screen, songs, library, listening, collections, platforms, now), HostDevice(screen),
                ears.live, effects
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
    val sounds = ModSounds(audio, files, songs, now)
    host.limitOf = sounds::limit
    val lines = ModLyricLines(manager, player, songs, main, ui)
    val questions = HostQuestions(manager, playback, player, songs, lines, facts, main)
    return Mods(
        manager, screen, ScriptLoader(client), songs, sounds, catalog, files, ModLyricEdits(manager, audio, songs), lines,
        ModDownloads(playback, songs), playback, questions, facts, ModVisuals(manager, ui, ModWording(config.textsPath), config.language), effects, ears,
        { ModAuthoring(readAsset) { config.language }.manual() }, ports, work, ui
    ) {
        // 播放器只在主线程上碰
        ui.launch { player.gate = HostGate(playback, songs, screen, facts, sounds::limit) }
        ears.start()
        work.launch { HostHooks(manager, playback, player, host, songs, library, insights, lines, main).follow() }
        work.launch { questions.follow() }
        work.launch { HostSignals(manager, player, songs, screen, facts, sounds::limit).follow() }
    }
}
