package moe.ouom.neriplayer.mod.authoring

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.authoring.trial.SubjectSamples
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.broker.data.ModRehearsal
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.hook.HookSamples
import moe.ouom.neriplayer.mod.hook.ModNetwork
import moe.ouom.neriplayer.mod.live.LiveSamples
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 可以单独试一下的内容。[key] 是 `source.search`、`menu.标识`、`button.设置项`、`gesture.地方.手势`、`task.标识`、`server.GET /路径`、`audio.chain`、`audio.listen`、`page.标识`、`bar.标识` 或钩子的名字 */
class ModTrial internal constructor(val key: String, val label: String, val kind: Kind) {
    enum class Kind { Source, Menu, Button, Gesture, Task, Sound, Hook, Event, Server, Live, Page, Bar }

    /** 需要用户先写点什么，例如搜索的关键词 */
    val takesText: Boolean get() = key in TAKES_TEXT || kind == Kind.Server && (':' in label || !label.startsWith("GET "))

    private companion object {
        val TAKES_TEXT = setOf(
            "source.search", "source.suggest", "source.open", ModHook.SearchResults.id, ModHook.SearchQuery.id, ModHook.LoadLyrics.id
        )
    }
}

/** [value] 和 [error] 只有一个不为空。[line] 是出错的那一行，从 1 开始 */
/** [at] 是出错的位置，知道时才有 */
class ModTrialResult(val value: JsonElement?, val error: String?, val millis: Long, val at: ScriptPosition? = null) {
    val line: Int? get() = at?.line
}

/**
 * 不离开编辑器就能运行模组的某一部分
 *
 * 权限照常核对，走的也是平时那条路，所以试出来的结果和真正使用时一样。只有收听记录换成编出来的，
 * 能读它的模组因此另外启动一次脚本。登录要由用户在应用的表单里填，
 * 会真的改动对方账号的都不在这里，例如 `create`、`like`、`save`、`comment` 和 `played`
 */
class ModTrials(
    private val manager: ModManager, val stage: ModStage = ModStage.None, private val nanoTime: () -> Long = System::nanoTime
) {
    /** 上一次搜到的歌和歌单，接着试播放地址和歌单内容时用得上 */
    private val songs = ConcurrentHashMap<String, JsonObject>()
    /** 模组标识和种类 → 上一次看到的歌单、专辑、歌手或分区的编号 */
    private val seen = ConcurrentHashMap<Pair<String, String>, String>()
    private val samples = HookSamples(manager.book, manager.startedAt)
    private val subjects = SubjectSamples(manager, sampleSong)

    fun of(mod: InstalledMod): List<ModTrial> {
        val declared = mod.contributions
        val methods = declared.source?.methods.orEmpty().filter { it in SOURCE_METHODS }.sortedBy(SOURCE_METHODS::indexOf)
        return methods.map { ModTrial("source.$it", it, ModTrial.Kind.Source) } +
            declared.menu.map { ModTrial("menu.${it.id}", it.title, ModTrial.Kind.Menu) } +
            mod.manifest.settings.filter { it.type == ModSettingType.Button }
                .map { ModTrial("button.${it.key}", it.title, ModTrial.Kind.Button) } +
            declared.gestures.mapNotNull(GestureSpot::of).map { ModTrial(it.handler, "${it.area.id} ${it.kind.id}", ModTrial.Kind.Gesture) } +
            declared.pages.map { ModTrial("page.${it.id}", it.title, ModTrial.Kind.Page) } +
            declared.buttons.filter { it.page == null }.map { ModTrial("bar.${it.id}", it.title, ModTrial.Kind.Bar) } +
            declared.tasks.map { ModTrial("task.${it.id}", it.id, ModTrial.Kind.Task) } +
            declared.server?.routes?.ifEmpty { listOf("GET /") }.orEmpty().map { ModTrial("server.$it", it, ModTrial.Kind.Server) } +
            listOf(ModTrial(SOUND, SOUND, ModTrial.Kind.Sound)).filter { declared.audio.isNotEmpty() } +
            listOfNotNull(declared.live).map { ModTrial("audio.listen", "audio.listen", ModTrial.Kind.Live) } +
            declared.hooks.map { ModTrial(it, it, ModTrial.Kind.Hook) } +
            declared.events.filter { ModHook.find(it) != null }.map { ModTrial(it, it, ModTrial.Kind.Event) }
    }

    fun find(mod: InstalledMod, key: String): ModTrial? = of(mod).firstOrNull { it.key == key }

    /** 着色器要等画出来才知道对不对。保存以后马上编译一遍，写错的地方直接记进日志，点一下就能跳到那一行 */
    suspend fun checkLooks(mod: InstalledMod) {
        val problems = stage.problems(mod).ifEmpty { return }
        val texts = try {
            manager.code(mod.id).let { code -> mapOf(PackPaths.ENTRY to code.script) + code.importable().orEmpty() }
        } catch (_: IOException) {
            emptyMap()
        }
        problems.forEach { problem -> manager.reportLook(mod.id, problem.message + shaderPlace(texts, problem)?.let { "\n    at $it" }.orEmpty()) }
    }

    /** 编译错误里的行号是从着色器开头数的，换成在写着它的那个文件里的位置。着色器是拼出来的就找不到了 */
    private fun shaderPlace(texts: Map<String, String>, problem: LookProblem): String? {
        val shader = problem.shader ?: return null
        val (file, text) = texts.entries.firstOrNull { shader in it.value } ?: return null
        val inside = SHADER_POSITION.find(problem.message)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        return "$file:${text.substring(0, text.indexOf(shader)).count { it == '\n' } + inside}"
    }

    /**
     * [playing] 是正在播放的歌，没有时用一首编出来的。[given] 换掉平时给模组的那几项内容，
     * 例如 `reason`、`page` 或 `song`，用来试各种情况
     */
    suspend fun run(
        modId: String, trial: ModTrial, text: String, playing: SongItem?, given: JsonObject = JsonObject(emptyMap())
    ): ModTrialResult = run(modId, trial, text, playing, given, ModTrigger.Tap)

    /** AI 工具发起的，做什么都算试运行，不能趁机改用户的账号 */
    internal suspend fun run(
        modId: String, trial: ModTrial, text: String, playing: SongItem?, given: JsonObject, trigger: ModTrigger
    ): ModTrialResult = if (trigger == ModTrigger.Tap) attempt(modId, trial, text, playing, given, trigger)
    else manager.during(modId, trigger) { attempt(modId, trial, text, playing, given, trigger) }

    private suspend fun attempt(
        modId: String, trial: ModTrial, text: String, playing: SongItem?, given: JsonObject, trigger: ModTrigger
    ): ModTrialResult {
        val started = nanoTime()
        return try {
            val answer = withContext(ModRehearsal) { answer(modId, trial, text, playing, given, trigger) }
            remember(modId, trial.key, answer)
            ModTrialResult(answer, null, elapsed(started))
        } catch (error: IOException) {
            ModTrialResult(null, error.message ?: "failed", elapsed(started), (error as? ModCallException)?.at)
        }
    }

    private suspend fun answer(
        modId: String, trial: ModTrial, text: String, playing: SongItem?, given: JsonObject, trigger: ModTrigger
    ): JsonElement = when (trial.kind) {
        ModTrial.Kind.Source -> ask(modId, trial, text, sampleSong, given, trigger)
        // 只算给人看，正在响的声音不受影响
        ModTrial.Kind.Sound -> manager.sound.describe(modId, response = true)
        ModTrial.Kind.Live -> playSamples(modId, given, trigger)
        ModTrial.Kind.Button -> JsonNull.also { manager.pressSetting(modId, trial.key.removePrefix("button."), trigger) }
        ModTrial.Kind.Gesture -> gesture(modId, trial, given, trigger)
        ModTrial.Kind.Bar -> trial.key.removePrefix("bar.").let { id ->
            JsonNull.also { manager.pressBar(modId, id, subjects.forBar(modId, id, given, playing), trigger) }
        }
        ModTrial.Kind.Menu -> trial.key.removePrefix("menu.").let { manager.runMenuItem(modId, it, subjects.forMenu(modId, it, given, playing), trigger) }
        ModTrial.Kind.Page -> manager.pages.look(modId, trial.key.removePrefix("page."), given, trigger)
        else -> ask(modId, trial, text, subjects.song(modId, given) ?: playing ?: sampleSong, JsonObject(given - "song"), trigger)
    }

    private suspend fun gesture(modId: String, trial: ModTrial, given: JsonObject, trigger: ModTrigger): JsonElement {
        val spot = checkNotNull(manager.find(modId)?.contributions?.gestures?.mapNotNull(GestureSpot::of)?.find { it.handler == trial.key })
        val direction = (given["direction"] as? JsonPrimitive)?.content ?: "next"
        return manager.runGesture(modId, spot, direction.takeIf { spot.kind == GestureKind.Drag }, trigger)
    }

    /** 事件平时只管通知，在这里和别的一样等它处理完，出错的话日志里已经有了 */
    private suspend fun ask(
        modId: String, trial: ModTrial, text: String, playing: SongItem, given: JsonObject, trigger: ModTrigger
    ): JsonElement {
        val hook = ModHook.find(trial.key)
        if (trial.kind == ModTrial.Kind.Task) return manager.runTask(modId, trial.label, trigger)
        val served = trial.kind == ModTrial.Kind.Server
        val input = when {
            served -> request(trial.label, text)
            hook != null -> samples.of(hook, playing, text)
            else -> sourceInput(modId, trial.label, text)
        }
        val permission = if (served) ModPermission.Server else hook?.permission ?: ModPermission.Source
        val method = if (served) ModManager.SERVER_REQUEST else trial.key
        // 钩子和事件平时没有人在等，试运行时也不问，看到的才和真正运行时一样
        val caller = if (trial.kind == ModTrial.Kind.Source) trigger.caller() else null
        return manager.call(
            modId, method, JsonObject(input + given), permission, caller = caller, ownRequests = trigger == ModTrigger.Trial
        )
    }

    /** 直接把请求交给脚本，不经过端口。[text] 填进路径里的第一个参数，路径没有参数时当作请求内容 */
    private fun request(route: String, text: String) = arguments {
        val (method, path) = route.split(' ', limit = 2)
        val values = generateSequence(text.ifEmpty { "1" }) { "1" }.iterator()
        put("method", method)
        put("path", path.split('/').joinToString("/") { if (it.startsWith(':')) values.next() else it })
        put("query", "")
        putJsonObject("headers") {}
        put("remote", "127.0.0.1")
        put("body", if (':' in path) "" else text)
    }

    /** 不用真的在放歌：送两秒编出来的声音，一帧处理完再送下一帧，看看脚本跟不跟得上 */
    private suspend fun playSamples(modId: String, given: JsonObject, trigger: ModTrigger): JsonElement {
        val spec = manager.find(modId)?.contributions?.live?.checked() ?: throw IOException("the mod is not listening")
        var slowest = 0L
        val frames = spec.fps * SAMPLE_SECONDS
        repeat(frames) { index ->
            val began = nanoTime()
            manager.deliverLive(modId, JsonObject(LiveSamples.frame(index, spec).toJson() + given), trigger = trigger)
            slowest = maxOf(slowest, elapsed(began))
        }
        return buildJsonObject {
            put("frames", frames)
            put("slowestMs", slowest)
        }
    }

    private fun sourceInput(modId: String, method: String, text: String) = arguments {
        when (method) {
            "search" -> {
                put("query", text)
                put("page", 1)
            }
            "suggest" -> put("text", text)
            "playlist", "album", "artist", "artistItems" -> {
                put("id", seen[modId to if (method == "artistItems") "artist" else method] ?: text)
                if (method != "artist") put("page", 1)
                if (method == "artistItems") put("tab", "songs")
            }
            "exploreMore" -> {
                put("section", seen[modId to "section"] ?: text)
                put("page", 1)
            }
            "url", "lyric" -> {
                put("song", songs[modId] ?: JsonObject(ModSongs.describe(sampleSong) + ("source" to JsonPrimitive(modId))))
                if (method == "url") {
                    put("quality", ModLevels.of(manager.find(modId)?.contributions?.source).candidates(ModQuality.High.key).first().id)
                    put("reason", ModUrlReason.Play.id)
                    put("network", ModNetwork.Wifi.id)
                    put("rejected", JsonNull)
                }
            }
            else -> accountInput(method, songs[modId] ?: JsonObject(ModSongs.describe(sampleSong) + ("source" to JsonPrimitive(modId))), text)
        }
    }

    /** 收藏、评论和链接这些只读不写的，对着上一次搜到的歌来试 */
    private fun JsonObjectBuilder.accountInput(method: String, song: JsonObject, text: String) {
        when (method) {
            "savedAlbums", "savedArtists" -> put("page", 1)
            "liked" -> put("songs", JsonArray(listOf(song)))
            "similar" -> put("song", song)
            "radio" -> {
                put("song", song)
                put("recent", JsonArray(emptyList()))
            }
            "open" -> put("url", text)
            "link", "comments" -> {
                put("target", JsonObject(song.filterKeys { it == "id" || it == "title" } + ("type" to JsonPrimitive("song"))))
                if (method == "comments") {
                    put("page", 1)
                    put("sort", "hot")
                    put("parent", JsonNull)
                }
            }
        }
    }

    private fun remember(modId: String, key: String, answer: JsonElement) {
        val first = firstItem(answer) ?: return
        when (key) {
            "source.search", "source.playlist" -> {
                songs[modId] = JsonObject(first + ("source" to JsonPrimitive(modId)))
                keep(modId, "album", first["album"])
                keep(modId, "artist", (first["artists"] as? JsonArray)?.firstOrNull())
            }
            "source.playlists" -> keep(modId, "playlist", first)
            "source.explore" -> keep(modId, "section", first)
            "source.savedAlbums" -> keep(modId, "album", first)
            "source.savedArtists" -> keep(modId, "artist", first)
        }
    }

    private fun keep(modId: String, kind: String, item: JsonElement?) {
        ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.let { seen[modId to kind] = it.content }
    }

    private fun firstItem(answer: JsonElement): JsonObject? {
        val items = answer as? JsonArray ?: (answer as? JsonObject)?.get("items") as? JsonArray
        return items?.firstOrNull() as? JsonObject
    }

    private fun elapsed(started: Long): Long = (nanoTime() - started) / 1_000_000

    private companion object {
        val SOURCE_METHODS = listOf(
            "search", "suggest", "url", "lyric", "home", "explore", "exploreMore", "playlists", "playlist", "album", "artist", "artistItems",
            "savedAlbums", "savedArtists", "liked", "similar", "radio", "comments", "link", "open"
        )
        const val SOUND = "audio.chain"
        val SHADER_POSITION = Regex("""error: (\d+)""")
        const val SAMPLE_SECONDS = 2
        val sampleSong = SongItem(
            id = 1L, name = "Sample", artist = "NeriPlayer", album = "", albumId = 0L, durationMs = 180_000L, coverUrl = null,
            channelId = ListenTogetherChannels.NETEASE, audioId = "1"
        )

        fun arguments(build: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(build)
    }
}
