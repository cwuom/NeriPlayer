package moe.ouom.neriplayer.mod.examples

import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.audio.FakeLxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.dialog.ModDialogStyle
import moe.ouom.neriplayer.mod.haptic.HapticReader
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.hook.ModOutput
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.hook.SungLine
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.EmptyBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.NoteBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.StatsBlock
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.ui.GestureTable
import moe.ouom.neriplayer.mod.ui.ShaderUniforms
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 文档里的示例模组原样跑一遍
 *
 * 社区会照着这些写法开发。这里失败说明应用的改动会弄坏已经发布的模组，应当改应用而不是改示例
 */
class ModExamplesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private lateinit var lists: ModLists
    private lateinit var audio: ModAudio
    private val manager get() = harness.manager
    private val song = SongItem(186016, "晴天", "周杰伦", "Netease叶惠美", 18905, 269_000, null)

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        lists = ModLists(manager)
        audio = ModAudio(manager, FakeLxPlatforms(), ModMedia(), harness.clock::get)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private fun assertNoErrors(modId: String) {
        val errors = manager.logs.of(modId).filter { it.level == 'e' || it.level == 'w' }
        assertTrue("$modId: ${errors.joinToString { it.message }}", errors.isEmpty())
    }

    private suspend fun click(modId: String, item: String, song: SongItem = this.song) =
        manager.runMenuItem(modId, item, song)

    private suspend fun install(name: String, change: (String) -> String = { it }): InstalledMod =
        harness.install(change(example(name))).also {
            assertNull("$name: ${it.haltMessage}", it.halt)
            assertNoErrors(it.id)
        }

    @Test
    fun everyExampleInstallsAndUsesThePermissionsItAsksFor() = runBlocking {
        val files = checkNotNull(examples.listFiles()).filter { it.extension == "js" }
        assertTrue("examples are missing in $examples", files.size >= 13)
        for (file in files) {
            val mod = install(file.name)
            val script = example(file.name).substringAfter("*/")
            if (mod.manifest.kind == ModKind.Lx) continue
            mod.manifest.requestedPermissions.forEach { permission ->
                assertTrue("${file.name} never uses ${permission.id}", usage.getValue(permission).split('|').any(script::contains))
            }
            mod.manifest.settings.forEach { setting ->
                val use = if (setting.type == ModSettingType.Button) "onClick" else "get"
                assertTrue("${file.name} never reads ${setting.key}", "settings.$use('${setting.key}'" in script)
                if (setting.type == ModSettingType.Select) {
                    assertTrue(setting.options.any { it.value == setting.default?.content })
                }
            }
            val ui = mod.contributions.ui
            val shaders = ui.effects.values + listOfNotNull(ui.background?.shader?.let { ModEffect(it, uniforms = ui.background?.uniforms) })
            shaders.forEach { effect ->
                assertEquals(file.name, effect.uniforms.orEmpty().keys, ShaderUniforms(effect.shader).values(effect.uniforms).keys)
            }
        }
        val ids = files.map { ModManifestParser.parse(it.readText()).id }
        assertEquals("every example needs its own id", ids.size, ids.toSet().size)
        for (document in listOf("README.md", "README_EN.md")) {
            val listed = File(documentation, document).readText()
            files.forEach { assertTrue("${it.name} is missing in $document", "examples/${it.name}" in listed) }
        }
    }

    @Test
    fun nightListeningFollowsItsSettingsAndComparesWithTheOriginal() = runBlocking {
        val mod = install("night-listening.js")
        fun nodes() = manager.sound.plan.value.chain?.nodes.orEmpty().associateBy { it.id }
        harness.waitFor("the chain") { nodes().size == 4 }
        assertEquals(listOf("bass", "even", "room", "speakers"), nodes().keys.toList())
        assertEquals(-5f, nodes().getValue("bass").values[2])
        manager.setSetting(mod.id, "room", JsonPrimitive("hall"))
        manager.setSetting(mod.id, "headphones", JsonPrimitive(false))
        harness.waitFor("the hall") { nodes()["room"]?.mix == 0.18f && nodes()["speakers"]?.enabled == false }
        click(mod.id, "compare")
        harness.waitFor("the original sound") { nodes().values.none { it.enabled } }
        // 示例发出提示就结束，不等它送到，所以点击回来时提示可能还在路上
        harness.waitFor("the message about the original") { harness.services.calls.size == 1 }
        click(mod.id, "compare")
        harness.waitFor("the effects without the switch the user turned off") { nodes().values.map { it.enabled } == listOf(true, true, true, false) }
        harness.waitFor("the message about the effects") { harness.services.calls.size == 2 }
        assertEquals(listOf("toast:夜间聆听:正在听原声", "toast:夜间聆听:正在听夜间效果"), harness.services.calls.toList())
        assertNoErrors(mod.id)
    }

    @Test
    fun templateRemembersSongsAndSurvivesMissingPermissions() = runBlocking {
        val mod = install("safe-template.js")
        click(mod.id, "remember")
        click(mod.id, "remember")
        click(mod.id, "remember", song.copy(id = 2, name = "Two"))
        assertEquals(listOf("toast:安全模板:已记住 1 首歌", "toast:安全模板:已记住 1 首歌", "toast:安全模板:已记住 2 首歌"), harness.services.calls.toList())
        manager.setGranted(mod.id, ModPermission.Storage, false)
        click(mod.id, "remember")
        assertEquals("toast:安全模板:已记住 0 首歌", harness.services.calls.last())
        manager.setSetting(mod.id, "enabled", JsonPrimitive(false))
        harness.waitFor("the switch") { runBlocking { manager.settings(mod.id) }["enabled"] == JsonPrimitive(false) }
    }

    @Test
    fun birthdayDecoratesOnlyTheChosenDay() = runBlocking {
        val mod = install("birthday.js")
        manager.setSetting(mod.id, "month", JsonPrimitive(3))
        manager.setSetting(mod.id, "day", JsonPrimitive(21))
        manager.setSetting(mod.id, "name", JsonPrimitive("Neri"))
        harness.waitFor("the new date") {
            manager.find(mod.id)?.contributions?.ui?.schedule?.singleOrNull()?.let { it.isActive("2026-03-21") && "Neri" in it.texts.toString() } == true
        }
        assertTrue("an ordinary day", manager.appearance.value.icons.isEmpty())
        harness.today = LocalDate.parse("2026-03-21")
        manager.refreshToday()
        harness.waitFor("the cake") { manager.appearance.value.icons.keys == setOf("nav.home", "home.title") }
        assertEquals("Neri，生日快乐", manager.appearance.value.texts("zh-CN")["home_greeting_noon"])
    }

    @Test
    fun lyricsCleanerRemovesOnlyTheCreditsAtTheTop() = runBlocking {
        val mod = install("lyrics-cleaner.js")
        val lyric = "[ti:晴天]\n[00:00.00]作词 : 周杰伦\n[00:01.00]编曲：周杰伦\n[00:29.00]故事的小黄花\n[01:00.00]制作人: 不是名单"
        assertEquals(
            "[ti:晴天]\n[00:29.00]故事的小黄花\n[01:00.00]制作人: 不是名单",
            audio.changeLyrics(song, ModLyricKind.Original, lyric)
        )
        manager.setSetting(mod.id, "credits", JsonPrimitive(false))
        assertNull(audio.changeLyrics(song, ModLyricKind.Original, lyric))
        manager.setSetting(mod.id, "mask", JsonPrimitive("小黄花 29 (x"))
        assertTrue(
            "numbers in the time tags stay",
            audio.changeLyrics(song, ModLyricKind.Original, lyric).orEmpty().contains("[00:29.00]故事的♪")
        )
        assertNoErrors(mod.id)
    }

    @Test
    fun searchFilterHidesCoversUnlessAsked() = runBlocking {
        install("search-filter.js")
        val songs = listOf(
            song, song.copy(id = 1, name = "晴天 (翻唱)"), song.copy(id = 2, durationMs = 20_000), song.copy(id = 3, durationMs = 0)
        )
        assertEquals(listOf(186016L, 3L), lists.search("netease", "晴天", songs).map(SongItem::id))
        assertEquals(listOf(186016L, 1L, 3L), lists.search("netease", "晴天 翻唱", songs).map(SongItem::id))
        val hidden = listOf(songs[1])
        assertEquals("an empty page would look broken", hidden, lists.search("netease", "晴天", hidden))
    }

    @Test
    fun smartQueueSkipsAndSpreadsArtists() = runBlocking {
        val mod = install("smart-queue.js")
        val playback = ModPlayback(manager)
        assertTrue(playback.mayPlay(song) && playback.mayPlay(song.copy(durationMs = 0)))
        assertFalse(playback.mayPlay(song.copy(name = "晴天 (伴奏)")) || playback.mayPlay(song.copy(durationMs = 20_000)))

        val queue = List(12) { song.copy(id = 1L + it, name = "歌 $it", artist = if (it < 6) "甲" else "乙") } + song.copy(id = 99, name = "铃声")
        val arranged = playback.arrange(queue, 3)
        assertEquals("the tapped song stays in front", queue[3], arranged.first())
        assertEquals(queue.take(12).toSet(), arranged.toSet())
        assertTrue("no long runs of one artist", arranged.map(SongItem::artist).zipWithNext().zipWithNext().none { (a, b) -> a.first == a.second && b.first == b.second })

        val clip = PlaybackLimit(PlaybackLimit.Kind.Preview)
        assertNull("clips play until the user turns this on", playback.limited(song, clip))
        manager.setSetting(mod.id, "clips", JsonPrimitive(true))
        harness.waitFor("the setting") { runBlocking { playback.limited(song, clip) } == ModLimitAnswer.Skip }
        assertNull(playback.limited(song, PlaybackLimit(PlaybackLimit.Kind.Refused, "member")))
        assertNoErrors(mod.id)
    }

    @Test
    fun endlessQueueStaysWithTheArtistAndSavesData() = runBlocking {
        val mod = install("endless-queue.js")
        val playback = ModPlayback(manager)
        harness.services.platforms.songs.getValue("5").apply {
            clear()
            addAll(listOf(song, song.copy(id = 2, name = "周杰伦 二"), song.copy(id = 3, name = "周杰伦 三", artist = "别人")))
        }
        assertEquals(listOf("周杰伦 二"), playback.more(song, 3).map(SongItem::name))
        assertTrue(playback.more(song.copy(artist = ""), 3).isEmpty())

        val long = song.copy(durationMs = 40 * 60_000L)
        assertEquals("standard", playback.quality(long, "exhigh", TrafficNetworkType.MOBILE))
        assertNull(playback.quality(long, "exhigh", TrafficNetworkType.WIFI))
        assertNull(playback.quality(song, "exhigh", TrafficNetworkType.MOBILE))
        assertNoErrors(mod.id)
    }

    @Test
    fun carLyricsShowTheLineOnlyOverBluetooth() = runBlocking {
        val mod = install("car-lyrics.js")
        val playback = ModPlayback(manager)
        val line = SungLine(0, "Hello", "你好", 0L, 1_000L, emptyList())
        assertNull(playback.shownText(song, line, ModOutput.Speaker))
        assertNull(playback.shownText(song, null, ModOutput.Bluetooth))
        val shown = checkNotNull(playback.shownText(song, line, ModOutput.Bluetooth))
        assertEquals("Hello" to "晴天 - 周杰伦", shown.title to shown.subtitle)
        manager.setSetting(mod.id, "translation", JsonPrimitive(true))
        harness.waitFor("the setting") { runBlocking { playback.shownText(song, line, ModOutput.Bluetooth) }?.title == "你好" }
        assertNoErrors(mod.id)
    }

    @Test
    fun coverGesturesSkipShowTheCoverAndPause() = runBlocking {
        val mod = install("cover-gestures.js")
        val owners = checkNotNull(GestureTable.of(listOf(mod))).owners
        val drag = GestureSpot(GestureArea.Cover, GestureKind.Drag)
        val hold = GestureSpot(GestureArea.Cover, GestureKind.LongPress)
        val twice = GestureSpot(GestureArea.Lyrics, GestureKind.DoubleTap)
        assertEquals(setOf(drag, hold, twice), owners.keys)
        manager.runGesture(mod.id, drag, "next")
        manager.runGesture(mod.id, drag, "previous")
        manager.runGesture(mod.id, hold, null)
        manager.runGesture(mod.id, twice, null)
        assertEquals(listOf("next", "previous", "show:cover", "toggle"), harness.services.calls)

        val motion = checkNotNull(manager.appearance.value.coverMotion)
        assertEquals("slide" to true, motion.style to motion.always)
        manager.setSetting(mod.id, "style", JsonPrimitive("toss"))
        harness.waitFor("the setting") { manager.appearance.value.coverMotion?.poses?.map(ModCoverPose::at)?.sorted() == listOf(0.6f, 1f) }
        assertNoErrors(mod.id)
    }

    @Test
    fun cleanNamesOnlyTouchesWhatIsShown() = runBlocking {
        val mod = install("clean-names.js")
        val video = song.copy(name = "晴天 (Official Video) [4K]", artist = "周杰伦 - Topic")
        val shown = ModPlayback(manager).details(video)
        assertEquals("晴天" to "周杰伦", shown.name to shown.artist)
        assertEquals("a bracket without those words stays", "晴天 (Live)", ModPlayback(manager).details(song.copy(name = "晴天 (Live)")).name)
        assertEquals("(Official Video)", ModPlayback(manager).details(song.copy(name = "(Official Video)")).name)

        assertEquals(listOf("晴天"), lists.playlist("netease", "1", "歌单", listOf(video)).map(SongItem::name))
        val own = listOf(video)
        assertSame(own, lists.playlist("local", "1", "歌单", own))
        assertNoErrors(mod.id)
    }

    @Test
    fun playCounterCountsQuickSkipsWithoutLosingAny() = runBlocking {
        val mod = install("play-counter.js")
        repeat(5) {
            manager.hooks.emit(ModHook.TrackChanged) {
                buildJsonObject { put("song", ModSongs.describe(song)); put("playing", true); put("positionMs", 0) }
            }
        }
        val stored = File(folder.root, "${mod.id}/data.json")
        harness.waitFor("five plays") { stored.exists() && "186016\",5]" in stored.readText() }
        for (part in listOf("1", "2")) manager.hooks.emit(ModHook.TrackChanged) {
            buildJsonObject {
                putJsonObject("song") { put("source", "bilibili"); put("id", "9"); put("partId", part); put("title", "P$part") }
                put("playing", true); put("positionMs", 0)
            }
        }
        harness.waitFor("each part on its own") { listOf("9:1\",1]", "9:2\",1]").all { it in stored.readText() } }
        click(mod.id, "count")
        assertEquals("toast:听歌次数:《晴天》听过 5 次", harness.services.calls.last())
        assertNoErrors(mod.id)
    }

    @Test
    fun settingsReshapeTheLookWithoutReinstalling() = runBlocking {
        val tuner = install("background-tuner.js")
        assertNull(manager.appearance.value.background?.background?.colors)
        manager.setSetting(tuner.id, "palette", JsonPrimitive("ocean"))
        manager.setSetting(tuner.id, "speed", JsonPrimitive(2.5))
        harness.waitFor("the new background") {
            manager.appearance.value.background?.background.let { it?.speed == 2.5f && it.colors?.size == 4 }
        }
        val snow = install("snow-effect.js")
        manager.setSetting(snow.id, "alpha", JsonPrimitive(0.3))
        harness.waitFor("the new opacity") { manager.appearance.value.layers.singleOrNull()?.effect?.alpha == 0.3f }
        val bars = install("spectrum-bars.js")
        harness.waitFor("the bars") { manager.appearance.value.layers.any { it.effect.slot == ModEffect.SLOT_BACKDROP } }
        assertEquals("the app fills this in", setOf("spectrum"), ShaderUniforms(bars.contributions.ui.effects.getValue("bars").shader).inputs)
        assertNull("drawing it does not wake the script", bars.contributions.live)
        install("cover-ripple.js")
        harness.waitFor("the ripple") { manager.appearance.value.cover?.id == "ripple" }
        install("custom-text.js")
        harness.waitFor("the new text") { manager.appearance.value.texts("zh-CN")["library_title"] == "我的收藏" }
        assertEquals("My shelf", manager.appearance.value.texts("en")["library_title"])
        manager.setEnabled(tuner.id, false)
        val aurora = install("aurora-background.js")
        harness.waitFor("the aurora") { manager.appearance.value.background?.modId == aurora.id }
        assertEquals(ModEffect.SLOT_BACKGROUND, manager.appearance.value.background?.shader?.effect?.slot)
        assertFalse(manager.appearance.value.texts.isEmpty())
    }

    @Test
    fun playlistHelperWorksWithTheUsersPlaylists() = runBlocking {
        val mod = install("playlist-helper.js")
        val host = harness.services
        host.playlists.getValue(1L) += song.copy(id = 5, name = "稻香")
        click(mod.id, "artist")
        assertEquals(listOf("playSongs:晴天,稻香:0", "toast:歌单助手:接下来还有 1 首"), host.calls.toList())
        host.answer = JsonPrimitive("2")
        click(mod.id, "add")
        assertEquals(listOf("add:2:晴天", "toast:歌单助手:放好了"), host.calls.takeLast(2))
        assertEquals("歌单 1" to "2 首", host.dialogs.last().items.first().let { it.title to it.detail })
        click(mod.id, "copy")
        assertEquals("copy:歌单助手:晴天 - 周杰伦", host.calls.last())
        host.answer = buildJsonObject { put("title", "今天听的") }
        manager.pressSetting(mod.id, "save")
        assertEquals("create:今天听的:晴天,我的录音", host.calls.takeLast(2).first())
        host.playlists.getValue(1L) += song.copy(id = 6)
        host.answer = Json.parseToJsonElement("""{"button":"移出歌单","values":{"songs":["0/0"]}}""")
        manager.pressSetting(mod.id, "tidy")
        assertEquals(listOf("remove:1:晴天", "toast:歌单助手:移出了 1 首"), host.calls.takeLast(2))
        val tidy = host.dialogs.last()
        assertEquals(ModDialogStyle.Sheet to true, tidy.style to tidy.buttons.single().danger)
        assertEquals(listOf("歌单 1" to true, "晴天" to false), tidy.choices.single().options.map { it.title to it.heading })
        assertEquals("everything is picked at first", setOf(1), tidy.choices.single().picked)
        assertNull("the progress is gone", host.progress.value)
        host.answer = null
        val before = host.calls.size
        click(mod.id, "add")
        manager.pressSetting(mod.id, "tidy")
        assertEquals("closing a dialog changes nothing", before, host.calls.size)
        assertNoErrors(mod.id)
    }

    private suspend fun choosePair(modId: String) {
        // 手机里的第一个歌单，和账号里的第二个歌单
        listOf(JsonPrimitive("local"), JsonPrimitive(0), JsonPrimitive("netease"), JsonPrimitive(1)).forEach(harness.services.answers::add)
        manager.pressSetting(modId, "choose")
    }

    private suspend fun sync(modId: String) = harness.services.calls.let { calls ->
        calls.clear()
        manager.pressSetting(modId, "sync")
        calls.toList()
    }

    @Test
    fun playlistSyncAsksFirstAndThenLeavesEqualListsAlone() = runBlocking {
        val mod = install("playlist-sync.js")
        val host = harness.services
        host.playlists.getValue(1L) += host.localSong
        manager.pressSetting(mod.id, "sync")
        assertEquals("toast:歌单同步:先选择要同步的两个歌单", host.calls.last())
        choosePair(mod.id)
        assertEquals(listOf("手机里的歌单", "网易云音乐"), host.dialogs.first().items.map { it.title })
        assertEquals("a platform nobody signed in to is not offered", listOf("新建一个歌单", "歌单 5", "歌单 6"), host.dialogs.last().items.map { it.title })

        host.answer = null
        assertTrue("nothing is written before the user agrees", sync(mod.id).isEmpty())
        assertEquals("加到「歌单 6」 1 首：\n晴天 - 周杰伦\n\n有 1 首在另一边没找到，先跳过", host.dialogs.last().message)
        host.answer = JsonPrimitive(true)
        assertEquals(listOf("add:netease:6:晴天", "toast:歌单同步:同步好了"), sync(mod.id))
        val asked = host.dialogs.size
        assertEquals(listOf("toast:歌单同步:没有要改的，有 1 首在另一边没找到"), sync(mod.id))
        host.playlists.getValue(1L) -= host.localSong
        assertEquals("a song that is gone is no longer missed", listOf("toast:歌单同步:两边已经一样了"), sync(mod.id))
        assertEquals(asked, host.dialogs.size)
        assertNoErrors(mod.id)
    }

    @Test
    fun playlistSyncRunsByItselfOnlyWhenAllowedAndNeverRemovesThen() = runBlocking {
        val mod = install("playlist-sync.js")
        val host = harness.services
        val account = host.platforms
        host.playlists.getValue(1L) += song.copy(id = 5, name = "稻香")
        choosePair(mod.id)
        sync(mod.id)
        account.songs.getValue("6") += account.song(3, "夜曲", "周杰伦")
        host.calls.clear()
        manager.runTask(mod.id, "sync")
        assertTrue("the switch is off", host.calls.isEmpty())
        manager.setSetting(mod.id, "auto", JsonPrimitive(true))
        harness.waitFor("the switch") { runBlocking { manager.settings(mod.id) }["auto"] == JsonPrimitive(true) }
        manager.runTask(mod.id, "sync")
        assertEquals("a new song on the other side comes over", listOf("add:1:夜曲"), host.calls.toList())

        host.playlists.getValue(1L).removeAll { it.name == "稻香" }
        host.calls.clear()
        manager.runTask(mod.id, "sync")
        assertTrue("a song the user took out is neither put back nor removed elsewhere", host.calls.isEmpty())
        assertEquals(listOf("toast:歌单同步:没有要加的歌。有 1 首只从一边移出了，打开“移出也同步”才会一起移出"), sync(mod.id))
        manager.setSetting(mod.id, "removals", JsonPrimitive(true))
        assertEquals(
            listOf("confirm:网易云音乐:歌单 6:稻香 - 周杰伦", "remove:netease:6:稻香", "toast:歌单同步:同步好了"), sync(mod.id)
        )
        assertEquals("从「歌单 6」移出 1 首：\n稻香 - 周杰伦", host.dialogs.last().message)
        assertNoErrors(mod.id)
    }

    @Test
    fun playlistSyncLooksAgainForASongThatCouldNotBeCheckedJustThen() = runBlocking {
        val mod = install("playlist-sync.js")
        val host = harness.services
        host.playlists.getValue(1L) += listOf(host.localSong, song.copy(id = 5, name = "稻香"))
        choosePair(mod.id)
        manager.setSetting(mod.id, "auto", JsonPrimitive(true))
        harness.waitFor("the switch") { runBlocking { manager.settings(mod.id) }["auto"] == JsonPrimitive(true) }
        host.platforms.broken = "稻香" to IOException("no connection")
        host.calls.clear()
        manager.runTask(mod.id, "sync")
        assertEquals(listOf("add:netease:6:晴天"), host.calls.toList())
        assertEquals(listOf("toast:歌单同步:还有 1 首这次没有查完，再同步一次接着查"), sync(mod.id))

        host.platforms.broken = null
        host.calls.clear()
        manager.runTask(mod.id, "sync")
        assertEquals("nobody had to press a button", listOf("add:netease:6:稻香"), host.calls.toList())
        assertNoErrors(mod.id)
    }

    @Test
    fun playlistSyncDoesNotPutTheOldPlaylistsBackAfterOthersWereChosen() = runBlocking {
        val mod = install("playlist-sync.js")
        val host = harness.services
        choosePair(mod.id)
        val (reading, goOn) = List(2) { CompletableDeferred<Unit>() }
        host.platforms.beforeReading = { reading.complete(Unit); goOn.await() }
        val syncing = launch(Dispatchers.Default) { manager.pressSetting(mod.id, "sync") }
        reading.await()
        manager.pressSetting(mod.id, "choose")
        assertEquals("toast:歌单同步:正在同步，请等一下", host.calls.last())
        goOn.complete(Unit)
        syncing.join()

        host.platforms.beforeReading = {}
        listOf(JsonPrimitive("local"), JsonPrimitive(0), JsonPrimitive("netease"), JsonPrimitive(0)).forEach(host.answers::add)
        manager.pressSetting(mod.id, "choose")
        assertTrue(host.calls.last(), "「歌单 5」" in host.calls.last())
        assertNoErrors(mod.id)
    }

    @Test
    fun playlistSyncKeepsASongAsLongAsOneOfItsCounterpartsIsThere() = runBlocking {
        val mod = install("playlist-sync.js")
        val host = harness.services
        val account = host.platforms
        val local = host.playlists.getValue(1L).apply { clear() }
        fun same(id: Long) = song.copy(id = id, name = "夜曲", durationMs = 200_000)
        val night = account.song(3, "夜曲", "周杰伦")
        account.songs.getValue("6") += listOf(night, account.song(4, "稻香", "周杰伦"))
        local += listOf(same(11), same(12), song.copy(id = 13, name = "稻香", durationMs = 200_000))
        choosePair(mod.id)
        manager.setSetting(mod.id, "removals", JsonPrimitive(true))
        harness.waitFor("the switch") { runBlocking { manager.settings(mod.id) }["removals"] == JsonPrimitive(true) }
        val nothing = listOf("toast:歌单同步:两边已经一样了")
        assertEquals(nothing, sync(mod.id))

        local.removeAt(0)
        assertEquals("the other one is still there", nothing, sync(mod.id))
        local[0] = same(14)
        assertEquals("another version took its place", nothing, sync(mod.id))
        // 平台那边移出了，手机里同时又加了一首一样的
        account.songs.getValue("6") -= night
        account.songs.getValue("5") += night
        local += same(15)
        assertEquals("it is about to come back", listOf("add:netease:6:夜曲", "toast:歌单同步:同步好了"), sync(mod.id))
        local.removeAll { it.name == "夜曲" }
        assertEquals(listOf("confirm:网易云音乐:歌单 6:夜曲 - 周杰伦", "remove:netease:6:夜曲", "toast:歌单同步:同步好了"), sync(mod.id))
        assertNoErrors(mod.id)
    }

    @Test
    fun playlistSyncSaysWhatThePlatformDidNotRemove() = runBlocking {
        val mod = install("playlist-sync.js")
        val host = harness.services
        host.playlists.getValue(1L) += song.copy(id = 5, name = "稻香")
        choosePair(mod.id)
        manager.setSetting(mod.id, "removals", JsonPrimitive(true))
        harness.waitFor("the switch") { runBlocking { manager.settings(mod.id) }["removals"] == JsonPrimitive(true) }
        sync(mod.id)
        host.playlists.getValue(1L).removeAll { it.name == "稻香" }
        host.platforms.accepts = 0
        assertEquals("toast:歌单同步:还有 1 首没有改成，再同步一次接着做", sync(mod.id).last())
        host.platforms.accepts = Int.MAX_VALUE
        assertEquals("toast:歌单同步:同步好了", sync(mod.id).last())
        assertEquals("toast:歌单同步:两边已经一样了", sync(mod.id).last())
        assertNoErrors(mod.id)
    }

    @Test
    fun playlistSyncTrustsOnlyWhatItReadsBack() = runBlocking {
        val mod = install("playlist-sync.js")
        val host = harness.services
        host.playlists.getValue(1L) += song.copy(id = 5, name = "稻香")
        choosePair(mod.id)
        host.platforms.accepts = 1
        assertEquals(listOf("add:netease:6:晴天,稻香", "toast:歌单同步:还有 1 首没有改成，再同步一次接着做"), sync(mod.id))
        assertEquals("the one that was not taken is tried again", "add:netease:6:稻香", sync(mod.id).first())
        host.platforms.songs.getValue("6").clear()
        val failure = runCatching { sync(mod.id) }.exceptionOrNull()
        assertTrue("$failure", "先不同步" in failure?.message.orEmpty())
        assertTrue("an empty answer never empties the other side", host.calls.isEmpty())
    }

    @Test
    fun listeningReportCountsTheYearAndFindsUnheardDownloads() = runBlocking {
        val mod = install("listening-report.js")
        val host = harness.services
        manager.pressSetting(mod.id, "report")
        val report = host.dialogs.single().message
        assertTrue(report, "听了 0.8 小时，5 首歌，4 天有音乐" in report && "最常听《听过 0》，9 次" in report && "3 月听得最多，一天里最常在 23 点" in report)
        assertTrue(host.calls.first(), host.calls.first().endsWith("常听:听过 0,听过 1,听过 2,听过 3,听过 4"))
        host.data.files += host.data.heard.first()
        host.answer = JsonPrimitive("keep")
        manager.pressSetting(mod.id, "unheard")
        assertEquals("5 首下载了还没听过", host.dialogs.last().title)
        assertEquals("create:还没听过:下载 0,下载 1,下载 2,下载 3,下载 4", host.calls.takeLast(2).first())
        host.answer = JsonPrimitive("delete")
        manager.pressSetting(mod.id, "unheard")
        assertEquals(listOf("deleteFiles:下载 0,下载 1,下载 2,下载 3,下载 4", "toast:听歌报告:删掉了 5 首"), host.calls.takeLast(2))
        manager.pressSetting(mod.id, "unheard")
        assertEquals("toast:听歌报告:下载的歌都听过了", host.calls.last())
        assertNoErrors(mod.id)
    }

    @Test
    fun gentleFadeAsksFirstAndPutsTheVolumeBack() = runBlocking {
        val mod = install("gentle-fade.js") { it.replace("* 60000", "* 12").replace("STEP_UP_MS = 1100", "STEP_UP_MS = 1") }
        val host = harness.services
        host.consent = { harness.clock.addAndGet(1_000L); ModConsentAnswer.Allow }
        manager.pressSetting(mod.id, "feel")
        assertEquals(listOf("vibrate:click+click"), host.calls.toList())
        assertEquals("the option stays on", JsonPrimitive(true), manager.settings(mod.id)["vibrate"])
        manager.setGranted(mod.id, ModPermission.PlayerControl, false)
        val clock = launch(Dispatchers.Default) { while (true) { delay(1); harness.clock.addAndGet(1_000L) } }
        manager.pressSetting(mod.id, "start")
        clock.cancel()
        assertEquals(listOf("setting:vibrate", "player.control"), host.consents.map { it.wish.key })
        assertEquals(listOf("pause", "vibrate:tick"), host.calls.drop(1))
        assertEquals("the volume is back", 9, host.volume)
        manager.setGranted(mod.id, ModPermission.Volume, false)
        host.consent = { ModConsentAnswer.Deny }
        manager.pressSetting(mod.id, "start")
        assertEquals("a refusal ends it", 2, host.calls.size - 1)
        assertNoErrors(mod.id)
        manager.setGranted(mod.id, ModPermission.Volume, true)
        manager.setGranted(mod.id, ModPermission.Vibrate, false)
        val again = launch(Dispatchers.Default) { while (true) { delay(1); harness.clock.addAndGet(1_000L) } }
        runCatching { manager.pressSetting(mod.id, "start") }
        again.cancel()
        assertEquals("the volume is back even without the vibration", "pause" to 9, host.calls.last() to host.volume)
    }

    /** 应用一次最多收 5000 首，这里换成 2 首来试 */
    @Test
    fun aLongListOfUnheardDownloadsIsSavedInParts() = runBlocking {
        val mod = install("listening-report.js") { it.replace("MOST = 5000", "MOST = 2") }
        harness.services.answer = JsonPrimitive("keep")
        manager.pressSetting(mod.id, "unheard")
        assertEquals(
            listOf("create:还没听过:下载 0,下载 1", "add:9:下载 2,下载 3", "add:9:下载 4", "toast:听歌报告:存好了"), harness.services.calls.takeLast(4)
        )
        assertNoErrors(mod.id)
    }

    @Test
    fun hapticLabPlaysWhatIsTapped() = runBlocking {
        val lab = manager.pages.open(install("haptic-lab.js").id, ModPageTarget("lab"))
        val calls = harness.services.calls
        suspend fun button(title: String) = lab.press(
            checkNotNull(lab.state.value.blocks.filterIsInstance<ButtonsBlock>().flatMap { it.items }.first { it.title == title }.action?.run)
        )
        lab.load()
        val rows = lab.state.value.blocks.filterIsInstance<ListBlock>().flatMap { it.items }
        assertEquals("every name can be tried", HapticReader.names.sorted(), rows.map { it.key }.sorted())
        assertEquals(listOf("click", "thud"), rows.filter { "厂家调过" in it.detail }.map { it.key })
        rows.forEach { row -> harness.clock.addAndGet(10_000L); lab.press(checkNotNull(row.action?.run)) }
        assertEquals(rows.size, calls.size)
        for (curve in listOf("呼吸", "拉弓", "引擎")) { harness.clock.addAndGet(10_000L); button(curve) }
        assertEquals(List(3) { "vibrate:curve" }, calls.takeLast(3))
        harness.clock.addAndGet(10_000L)
        repeat(8) { button("落下") }
        button("震给我看")
        assertEquals("the longest one still fits", "vibrate:" + List(8) { "thud" }.joinToString("+"), calls.last())
        lab.close()
    }

    @Test
    fun beatHapticsFollowsTheDrums() = runBlocking {
        val mod = install("beat-haptics.js")
        val listening = launch(Dispatchers.Default) { manager.keepListening() }
        harness.waitFor("two beats") { harness.services.calls.size >= 2 }
        listening.cancel()
        assertEquals("a beat of 0.8 is not a heavy one yet", setOf("vibrate:click"), harness.services.calls.toSet())
        assertNoErrors(mod.id)
    }

    @Test
    fun listeningPageShowsWhatWasPlayed() = runBlocking {
        val mod = install("listening-page.js")
        val button = ModBars.buttons(manager.mods.value, ModBars.LIBRARY).single().button
        val report = manager.pages.open(mod.id, checkNotNull(button.page))
        report.load()
        assertEquals("还没有记录", report.state.value.blocks.filterIsInstance<EmptyBlock>().single().title)
        val other = song.copy(id = 9, name = "夜曲", artist = "别人")
        for ((played, millis) in listOf(song to 120_000L, song to 60_000L, other to 60_000L, other to 5_000L)) {
            manager.hooks.emit(ModHook.TrackFinished) {
                buildJsonObject { put("song", ModSongs.describe(played)); put("playedMs", millis); put("completed", true) }
            }
        }
        val stored = File(folder.root, "${mod.id}/data.json")
        harness.waitFor("three plays, the skipped one does not count") { stored.exists() && stored.readText().split("\"ms\"").size == 4 }
        report.load()
        val blocks = report.state.value.blocks
        assertEquals(listOf("4", "2", "2"), blocks.filterIsInstance<StatsBlock>().single().items.map { it.value })
        assertEquals(listOf("晴天", "夜曲"), blocks.filterIsInstance<SongsBlock>().single().items.map(SongItem::name))
        val artist = manager.pages.open(mod.id, checkNotNull(blocks.filterIsInstance<ListBlock>().single().items.first().action?.open))
        artist.load()
        assertEquals("周杰伦", artist.state.value.title)
        assertEquals(listOf("晴天"), artist.state.value.blocks.filterIsInstance<SongsBlock>().single().items.map(SongItem::name))
        listOf(report, artist).forEach { it.close() }
        assertNoErrors(mod.id)
    }

    @Test
    fun quickNotesShowUpWhereTheyWereWritten() = runBlocking {
        val mod = install("quick-notes.js")
        val album = ModSubject.Collection(ModSubject.ALBUM, "netease", "18905", "叶惠美")
        val placed = listOf("player", "playlist", "album", "artist").map { ModBars.cards(manager.mods.value, it).single() }
        assertEquals(setOf("note"), placed.map { it.target.page }.toSet())
        val card = manager.pages.open(mod.id, manager.pageFor(placed.first().target, album))
        card.load()
        assertEquals("nothing written, nothing shown", emptyList<Any>(), card.state.value.blocks)
        val answers = harness.services.answers
        answers += buildJsonObject { put("text", " 高中时常听 ") }
        manager.runMenuItem(mod.id, "write", album)
        fun note() = card.state.value.blocks.filterIsInstance<NoteBlock>().singleOrNull()
        harness.waitFor("the open card to follow") { note()?.text == "高中时常听" }
        val other = manager.pages.open(mod.id, manager.pageFor(placed.first().target, album.copy(id = "2")))
        other.load()
        assertEquals("another album has its own", emptyList<Any>(), other.state.value.blocks)
        answers += buildJsonObject { put("text", "前奏一响就想起夏天") }
        manager.pressBar(mod.id, "player", ModSubject.Song(song))
        manager.pressBar(mod.id, "player", null)
        assertEquals("nothing is playing, nothing is asked", 2, harness.services.dialogs.size)
        val all = manager.pages.open(mod.id, ModPageTarget("all"))
        all.load()
        assertEquals(setOf("叶惠美" to "高中时常听", "晴天" to "前奏一响就想起夏天"), all.state.value.blocks.filterIsInstance<ListBlock>().single().items.map { it.title to it.detail }.toSet())
        answers += buildJsonObject { put("text", "") }
        card.press(checkNotNull(note()?.button?.action?.run))
        harness.waitFor("an empty text takes it back") { note() == null }
        listOf(card, other, all).forEach { it.close() }
        assertNoErrors(mod.id)
    }

    @Test
    fun themeByTimeColorsTheAppAndTheHoliday() = runBlocking {
        val mod = install("theme-by-time.js")
        harness.waitFor("the color") { manager.appearance.value.theme.let { it?.seedHex != null && it.followCover } }
        manager.setSetting(mod.id, "cover", JsonPrimitive(false))
        harness.waitFor("the setting") { manager.appearance.value.theme?.followCover == false }
        harness.today = LocalDate.parse("2026-12-24")
        manager.refreshToday()
        harness.waitFor("the holiday") { manager.appearance.value.theme?.seedHex == "B23A3A" }
    }

    @Test
    fun coldStartShowsEverythingBeforeAnyScriptRuns() = runBlocking {
        listOf("platform-source.js", "background-tuner.js", "snow-effect.js", "custom-text.js", "safe-template.js").forEach { install(it) }
        val index = File(folder.root, "index.json")
        harness.waitFor("the saved state") { "记住这首歌" in index.readText() }
        val started = harness.connector.connections.get()
        val next = harness.create()
        harness.waitFor("the saved look") { next.appearance.value.layers.isNotEmpty() }
        assertEquals("示例平台", next.find("com.example.platform")?.contributions?.source?.name)
        assertEquals("记住这首歌", next.find("com.example.safe-template")?.contributions?.menu?.single()?.title)
        assertEquals("no script may run just because the app started", started, harness.connector.connections.get())
    }

    private companion object {
        val documentation = File(System.getProperty("neri.mod.docs"))
        val examples = File(System.getProperty("neri.mod.examples"))

        fun example(name: String): String = File(examples, name).readText()

        val usage = mapOf(
            ModPermission.Network to "neri.http.fetch", ModPermission.LocalNetwork to "'server'",
            ModPermission.Storage to "neri.storage", ModPermission.Source to "neri.source(",
            ModPermission.Account to "login:", ModPermission.PlayerRead to "player.", ModPermission.AudioRead to "neri.audio.listen",
            ModPermission.PlayerControl to "neri.player", ModPermission.PlaybackModify to "neri.hook('p",
            ModPermission.AudioEffects to "neri.audio.chain",
            ModPermission.ListsModify to "'playlist.load'", ModPermission.MetadataModify to "neri.hook('",
            ModPermission.PlatformRead to "neri.platform.", ModPermission.Gesture to "neri.gesture(",
            ModPermission.LyricsModify to "'lyrics.load'", ModPermission.SearchModify to "'search.results'",
            ModPermission.Menu to "neri.menu(", ModPermission.Toast to "neri.ui.toast|neri.ui.snackbar",
            ModPermission.Background to "neri.ui.background", ModPermission.Effect to "neri.ui.effect|neri.ui.coverMotion",
            // 图标和文字也可以只写在 schedule 里
            ModPermission.Icon to "icons:", ModPermission.Text to "text",
            ModPermission.LibraryRead to "neri.library.songs", ModPermission.LibraryWrite to "neri.library.create|neri.library.add",
            ModPermission.Vibrate to "neri.ui.vibrate", ModPermission.Sound to "neri.ui.sound", ModPermission.Volume to "neri.player.setVolume",
            ModPermission.PlatformRead to "neri.platform.", ModPermission.PlatformWrite to "neri.platform.add",
            ModPermission.Dialog to "neri.ui.dialog", ModPermission.Share to "neri.ui.copy", ModPermission.Theme to "neri.ui.theme",
            ModPermission.Server to "neri.server.listen(", ModPermission.LanServer to "lan:",
            ModPermission.HistoryRead to "neri.history.", ModPermission.DownloadsRead to "neri.downloads.list",
            ModPermission.DownloadsWrite to "neri.downloads.delete",
            ModPermission.Page to "neri.ui.page(|page) =>", ModPermission.Bar to "neri.ui.button(|neri.ui.tab(|neri.ui.card(",
            ModPermission.Home to "neri.ui.home("
        )
    }
}
