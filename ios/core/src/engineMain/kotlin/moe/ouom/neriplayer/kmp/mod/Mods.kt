package moe.ouom.neriplayer.kmp.mod

import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModFiles
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.disableAllModsOffline
import moe.ouom.neriplayer.mod.disableSuspectedMods
import moe.ouom.neriplayer.mod.forgetModCrash
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.keepModCrashClues
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.modsInUseAtCrash
import moe.ouom.neriplayer.mod.openModCrashClues
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode

/** 模组用到的位置和版本，由应用给出 */
class ModsConfig(
    /** 应用私有目录，脚本、设置和模组自己的数据都在它下面 */
    val homePath: String,
    /** 随应用附带的 `core.js`、自带模组等资料 */
    val assetsPath: String,
    val appVersion: String,
    /** 每次安装都不同，自带模组的内容可能跟着应用一起变了 */
    val installStamp: String,
    /** 界面语言，自带模组的名字和说明跟着它走 */
    val language: String,
    /** 界面文字的对照表，见 [ModWording] */
    val textsPath: String
)

/** 安全模式专用：在 [MusicCore] 之前调用，只改索引，不运行任何模组。返回关掉了几个 */
@Throws(NeriException::class)
fun turnOffAllMods(homePath: String): Int = try {
    disableAllModsOffline(File(homePath))
} catch (error: IOException) {
    throw error.toModException()
}

/** 安全模式专用：上次没打开成的时候正好在起作用的模组的名字 */
fun modsInUseAtCrash(homePath: String): List<String> = modsInUseAtCrash(File(homePath))

/** 安全模式专用：只关掉 [modsInUseAtCrash] 说的那几个，返回关掉了几个 */
@Throws(NeriException::class)
fun turnOffSuspectedMods(homePath: String): Int = try {
    disableSuspectedMods(File(homePath))
} catch (error: IOException) {
    throw error.toModException()
}

/** 一再出错、已经替用户停用了的模组，还没有告诉过用户 */
class ModHaltNews internal constructor(internal val mods: List<InstalledMod>) {
    val names: List<String> get() = mods.map { it.manifest.name }
}

data class ModInstallResult(val name: String, val failedToRun: Boolean)

/** 歌曲、歌单、专辑和歌手的菜单里由模组加的一项 */
data class ModMenuEntry(val modId: String, val itemId: String, val title: String, val shapes: List<ModShape>)

/** 模组的安装、开关、设置和日志。播放、歌词和外观各有自己的入口 */
class Mods internal constructor(
    private val manager: ModManager, private val home: File, private val screen: HostScreen, private val loader: ScriptLoader, private val songs: SongBridge,
    /** 播放和下载从这里拿模组给的地址 */
    internal val sounds: ModSounds,
    catalog: ModCatalog,
    internal val files: ModFiles,
    /** 改写显示出来的歌词 */
    internal val lyrics: ModLyricEdits,
    /** 告诉模组正在唱哪一行 */
    val lines: ModLyricLines,
    val downloads: ModDownloads,
    private val playback: ModPlayback, private val questions: HostQuestions,
    /** 手机的状态，由界面告诉这里 */
    val device: ModDeviceFacts,
    /** 模组改的背景、动效、图标、文字和主题色 */
    val visuals: ModVisuals,
    /** 模组对声音的处理 */
    val effects: ModEffects,
    /** 模组和画面听到的声音 */
    val ears: ModEars,
    /** 对模组平台上的内容做的事 */
    val deeds: ModSourceDeeds,
    /** 模组音源的电台 */
    val radio: ModRadioStation,
    readManual: () -> ApiManual, private val readEditorFiles: () -> Map<String, String>, ownPorts: HostPorts, private val work: CoroutineScope, private val ui: CoroutineScope, private val connect: () -> Unit
) {
    private val acts = ModActs(manager, screen, work)
    val logins: ModLogins = ModLogins(manager.accounts, manager::find, ui)

    /** 模组音源的搜索、推荐和歌单 */
    val sources: ModSources = ModSources(manager, catalog, songs, ui)

    /** 模组平台的评论，由应用自己的评论页来用 */
    internal val comments = HostComments(manager, songs, sources)

    /** 模组的页面和它放在各处的入口 */
    val places: ModPlaces = ModPlaces(manager, sources, songs, screen, ui, acts)

    /** 首页归哪个模组 */
    val homes: ModHomeTurns = ModHomeTurns(manager, ui)

    /** 播放页上由模组认的手势 */
    val gestures: ModGestures = ModGestures(manager, ui, acts)

    /** 模组改的搜索、歌单和首页 */
    val lists: ModListEdits = ModListEdits(manager, songs, ui)

    val ports: ModOpenPorts = ModOpenPorts(manager, ownPorts, ui)

    /** 每个模组做过什么 */
    val activity: ModActivity = ModActivity(manager, ui, screen.isShown, readManual)

    /** 启动时调用一次。只读一份索引，没有打开的模组时不会启动脚本引擎 */
    fun start(surface: ModSurface) {
        screen.surface = surface
        openModCrashClues(home)
        work.launch {
            // 能走到这里就是照常打开了，上次留下的先去掉，再记这一次的
            forgetModCrash(home)
            keepModCrashClues(home)
        }
        work.launch { manager.load() }
        work.launch { manager.keepTasks() }
        work.launch { manager.keepServers() }
        work.launch { manager.keepListening() }
        connect()
    }

    /** 改歌词的模组换了，或者改了它的设置，正在显示的歌词要重新读 */
    fun observeLyricEditors(onChange: () -> Unit): Subscription = Subscription(ui.launch {
        manager.mods.map { manager.answering(ModHook.LoadLyrics) }.distinctUntilChanged().drop(1).collect { onChange() }
    })

    /** 应用到了用户眼前或者退到后台时调用。回来时按日期生效的外观随之切换 */
    fun visibilityChanged(isShown: Boolean) {
        screen.isShown.value = isShown
        if (isShown) manager.refreshToday() else manager.traces.saveAll()
    }

    /** 用户在询问里打开了一个选项，正显示着这个模组设置的页面要重新读一次 */
    fun observeAgreed(onChange: (String) -> Unit): Subscription = Subscription(ui.launch { manager.agreedOptions.collect { onChange(it) } })

    /** 锁屏和控制中心上写什么。null 表示照旧，放的不是 [ModShownText.songKey] 那首时也照旧 */
    fun observeShownText(onChange: (ModShownText?) -> Unit): Subscription = Subscription(ui.launch { questions.shownText.collect { onChange(it) } })

    /** 有模组要改分享出去的文字。没有时不用等 [sharedText] */
    val changesSharedText: Boolean get() = manager.hooks.isActive(ModHook.ShareText)

    /** 分享 [song] 时附带的文字。[url] 是歌曲的链接，没有时为空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun sharedText(song: Song, text: String, url: String?): String = modGuarded { playback.sharedText(songs.item(song), text, url) }

    /** 要不要记进最近播放 */
    internal suspend fun mayRemember(song: Song): Boolean = !manager.hooks.isActive(ModHook.RecordHistory) || playback.mayRemember(songs.item(song))

    /** 撤销“不再提示”，模组下次用到时重新从头问起 */
    fun askAgain(id: String, wish: ModMuted) {
        manager.find(id)?.let { ModWish.find(it.manifest, wish.key) }?.let { manager.askAgain(id, it) }
    }

    fun observe(onChange: (List<ModInfo>) -> Unit): Subscription = Subscription(ui.launch {
        manager.mods.map { mods -> mods.map(InstalledMod::info) }.distinctUntilChanged().collect { onChange(it) }
    })

    // region 安装

    @Throws(NeriException::class, CancellationException::class)
    suspend fun readFile(path: String): ModCandidate = modGuarded { inspect(loader.fromFile(path)) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun readLink(address: String): ModCandidate = modGuarded { inspect(loader.fromUrl(address)) }

    /** 更新走和安装一样的确认页，新增的权限和网站在那里标出来。没有新内容时返回 null */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun checkUpdate(id: String): ModCandidate? = modGuarded {
        val mod = manager.find(id) ?: return@modGuarded null
        val found = inspect(loader.fromUrl(mod.manifest.updateUrl))
        if (found.info.id != id) throw IOException("the update belongs to ${found.info.id}")
        found.takeUnless { it.preview.isUnchanged }
    }

    private suspend fun inspect(code: ModPackage): ModCandidate = withContext(Dispatchers.Default) { ModCandidate(manager.inspect(code)) }

    /** [granted] 是用户在确认页勾着的权限编号 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun install(candidate: ModCandidate, granted: Set<String>): ModInstallResult = modGuarded {
        val grants = granted.mapNotNull(ModPermission::find).toSet() - unsupportedOnApple
        val mod = manager.install(candidate.preview, grants)
        ModInstallResult(mod.manifest.name, failedToRun = mod.halt != null)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun uninstall(id: String) = modGuarded { manager.uninstall(id) }

    /** 放弃对自带模组源码的修改，设置和数据保留 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun restore(id: String) = modGuarded { manager.restore(id) }

    /** 装着的这一份的全部文件，单个脚本时只有一个 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun files(id: String): ModContents = modGuarded { ModContents(manager.code(id)) }

    /** 分享给别人，或者拿到电脑上接着写。[forEditor] 时带上编辑器做补全和检查要用的文件 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun export(id: String, forEditor: Boolean): ModArchive = modGuarded {
        withContext(Dispatchers.Default) {
            val contents = ModContents(manager.code(id))
            val name = fileNameOf(manager.find(id)?.manifest?.name.orEmpty())
            ModArchive(if (contents.isPackage || forEditor) "$name.zip" else "$name.js", contents.archive(if (forEditor) readEditorFiles() else emptyMap()))
        }
    }

    // endregion

    // region 开关、权限和设置

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setOn(id: String, isOn: Boolean) = modGuarded { manager.setEnabled(id, isOn) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setGranted(id: String, right: String, granted: Boolean) = modGuarded {
        val permission = ModPermission.find(right) ?: return@modGuarded
        if (!granted || permission !in unsupportedOnApple) manager.setGranted(id, permission, granted)
    }

    /** 设置和数据都留着，返回关掉了几个 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun turnOffAll(): Int = modGuarded {
        val count = manager.mods.value.count(InstalledMod::switchedOn)
        manager.disableAll()
        count
    }

    /** 每首歌都先问洛雪源，关着时平台放不了才问 */
    fun setAsksScriptsFirst(id: String, isOn: Boolean) = manager.setLxMode(id, if (isOn) LxMode.Always else LxMode.Fallback)

    @Throws(NeriException::class, CancellationException::class)
    suspend fun fields(id: String): List<ModField> = modGuarded {
        val saved = manager.settings(id)
        manager.find(id)?.manifest?.settings.orEmpty().map { ModField.of(it, saved[it.key]) }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setText(id: String, key: String, value: String) = save(id, key, JsonPrimitive(value.take(ModField.MAX_TEXT_CHARS)))

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setSwitch(id: String, key: String, isOn: Boolean) = save(id, key, JsonPrimitive(isOn))

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setNumber(id: String, key: String, value: Double) {
        val setting = manager.find(id)?.manifest?.settings?.firstOrNull { it.key == key } ?: return
        save(id, key, JsonPrimitive(ModField.rounded(setting, value)))
    }

    private suspend fun save(id: String, key: String, value: JsonPrimitive) = modGuarded { manager.setSetting(id, key, value) }

    /** 设置里的按钮。可能要联网，离开页面以后也继续做完，失败时提示是哪个模组 */
    fun press(id: String, key: String) = act(id, "button $key") { manager.pressSetting(id, key) }

    private fun act(id: String, what: String, action: suspend () -> Unit) {
        acts.run(id, what, action)
    }

    // endregion

    // region 日志

    fun logs(id: String): List<ModLogEntry> =
        manager.logs.of(id).asReversed().map { ModLogEntry(it.sequence, it.timeMillis, it.level == 'e', it.message) }

    fun clearLogs(id: String) = manager.logs.clear(id)

    /** 没有要说的时候是空的。用户看过以后要调用 [haltsSeen]，不然下次打开还会再说 */
    fun observeHalts(onChange: (ModHaltNews?) -> Unit): Subscription = Subscription(ui.launch {
        manager.haltNews.collect { mods -> onChange(if (mods.isEmpty()) null else ModHaltNews(mods)) }
    })

    fun haltsSeen(news: ModHaltNews) = manager.haltsSeen(news.mods)

    fun observeLogs(onChange: () -> Unit): Subscription = Subscription(ui.launch { manager.logs.revision.collect { onChange() } })

    // endregion

    /** 这首歌最近一次放不了是因为什么，播放器只说得出是模组的问题 */
    fun trouble(song: Song): ModTrouble? = sounds.trouble(song)

    // region 菜单

    fun about(song: Song) = ModAbout(ModSubject.Song(songs.item(song)))

    /** 一次选了好几首 */
    fun about(songs: List<Song>) = ModAbout(ModSubject.Songs(this.songs.items(songs)))

    /** 只属于账号自己的列表不告诉模组，这时为 null */
    fun about(collection: CollectionRef): ModAbout? = collection.modSubject()?.let(::ModAbout)

    /** 模组加到菜单里的操作，只列对得上 [about] 的 */
    fun menu(about: ModAbout): List<ModMenuEntry> = manager.mods.value.filter { it.running && it.isGranted(ModPermission.Menu) }.flatMap { mod ->
        mod.contributions.menu.filter { it.appliesTo(about.subject) }.map { ModMenuEntry(mod.id, it.id, it.title, it.icon?.shapes().orEmpty()) }
    }

    fun runMenu(entry: ModMenuEntry, about: ModAbout) =
        act(entry.modId, "menu item ${entry.itemId}") { manager.runMenuItem(entry.modId, entry.itemId, about.subject) }

    // endregion

    /** 歌曲来自哪个模组，不是模组的歌时为 null */
    fun modName(song: Song): String? = song.modRef?.let { manager.find(it.modId)?.manifest?.name }
}
