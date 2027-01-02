package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.extension.ModAudioFormat
import moe.ouom.neriplayer.data.model.extension.ModFileInfo
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModNetworkException
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.audio.stream.levelOf
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModQualityLevel
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 模组随播放地址说的话：试听、拒绝、自己的音质、文件信息，以及应用告诉它的情况 */
class ModSourceAnswersTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private lateinit var audio: ModAudio
    private var network: String? = "wifi"
    private val song = SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef(ID, "1").mediaUri)

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        audio = ModAudio(harness.manager, FakeLxPlatforms(), ModMedia(), harness.clock::get) { network }
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    /** [url] 是函数体，[rest] 是音源的其他内容 */
    private suspend fun install(url: String, rest: String = "", vararg permissions: String): InstalledMod = harness.install(
        neri(
            (if ("ui.page" in permissions) "neri.ui.page({ id: 'member', title: 'Member', load: () => [] })\n" else "") +
                "neri.source({ name: 'Demo', $rest url: async (song, quality, request) => { $url } })",
            "permission source", "permission network *.example.com", *permissions.map { "permission $it" }.toTypedArray()
        )
    )

    private fun failure(quality: String = "exhigh"): IOException =
        assertThrows(IOException::class.java) { runBlocking { audio.resolve(song, quality) } }

    private fun refusal(quality: String = "exhigh") = failure(quality) as ModSongRefusedException

    @Test
    fun aRefusalKeepsItsReasonAndItsButton() = runBlocking {
        install("throw neri.source.refused({ reason: 'concert', message: ' Only at the concert ', action: { title: 'Buy a\\nticket', url: 'https://shop.example.org/1' } })")
        refusal().let {
            assertEquals("concert" to "Only at the concert", it.reason to it.userMessage)
            assertEquals(ModAction(ID, "Buy a ticket", url = "https://shop.example.org/1"), it.action)
            assertFalse(it.tryLower)
        }

        install("throw neri.source.refused('Closed today')")
        refusal().let { assertEquals("unavailable" to "Closed today", it.reason to it.userMessage) }

        install("throw neri.source.refused({ reason: '<b>', message: 'x'.repeat(9999), action: { url: 'content://secret' } })")
        refusal().let {
            assertEquals("unavailable" to 300, it.reason to it.userMessage?.length)
            assertNull("only addresses of the web are opened", it.action)
        }
        assertTrue("the author is told", "a button was left out" in harness.log(ID))
    }

    @Test
    fun aButtonLeadsOnlyWhereTheModMayGo() = runBlocking {
        val page = "throw neri.source.refused({ reason: 'member', action: { title: 'Join', page: 'member', params: { from: song.id } } })"
        install(page, "", "ui.page")
        assertEquals(ModAction(ID, "Join", page = "member", params = """{"from":"1"}"""), refusal().action)
        harness.manager.setGranted(ID, ModPermission.Page, false)
        assertNull(refusal().action)
        install(page.replace("page: 'member'", "page: 'other'"), "", "ui.page")
        assertNull("there is no such page", refusal().action)

        install("throw neri.source.refused({ action: { login: true } })")
        assertNull("this source has no sign-in", refusal().action)
    }

    @Test
    fun askingToSignInBringsTheSignInPage() = runBlocking {
        val login = "login: { submit: async () => ({ name: 'me' }) },"
        install("throw neri.source.refused({ reason: 'login', message: 'Sign in first' })", login, "account")
        refusal().let { assertEquals("Sign in first" to ModAction(ID, login = true), it.userMessage to it.action) }

        install("throw neri.account.expired()", login, "account")
        refusal().let { assertEquals("login" to ModAction(ID, login = true), it.reason to it.action) }
    }

    @Test
    fun lowerLevelsAreTriedOnlyWhenThatMayHelp() = runBlocking {
        val levels = "qualities: ['standard', 'high', 'lossless', { id: 'master', title: 'Master', like: 'hires' }],"
        install("console.log(quality); if (quality !== 'high') throw neri.source.refused({ reason: 'member', message: quality, tryLower: true }); return 'https://a.example.com/x'", levels)
        val stream = audio.resolve(song, "hires")
        assertEquals("exhigh", stream.quality)
        assertEquals("master\nlossless\nhigh", harness.log(ID))
        assertEquals("the file belongs to the level that was given", ModSongRef(ID, "1").cacheKey("exhigh"), stream.cacheKey)
    }

    @Test
    fun theFirstReasonIsShownWhenNoLevelHelps() = runBlocking {
        val levels = "qualities: ['standard', 'high', 'lossless', 'hires'],"
        install("throw neri.source.refused({ reason: 'member', message: quality, tryLower: true })", levels)
        assertEquals("hires", refusal("jymaster").userMessage)

        install("console.log(quality); throw neri.source.refused({ message: quality })", levels)
        assertEquals("lossless", refusal("lossless").userMessage)
        assertEquals("the mod did not ask for a lower one", "lossless", harness.log(ID))

        install("return quality === 'standard' ? 'https://a.example.com/x' : null", levels)
        assertEquals("a missing address means this level is missing", "standard", audio.resolve(song, "hires").quality)

        install("console.log(quality); throw neri.source.refused({ message: quality, tryLower: true })", levels)
        harness.manager.logs.clear(ID)
        val slow = ModAudio(harness.manager, FakeLxPlatforms(), ModMedia(), { harness.clock.getAndAdd(30_000) })
        assertThrows(ModSongRefusedException::class.java) { runBlocking { slow.resolve(song, "hires") } }
        assertEquals("nobody waits for four slow answers", "hires", harness.log(ID))
    }

    @Test
    fun ownLevelsAreHandedOverUnchanged() = runBlocking {
        val levels = "qualities: ['standard', { id: 'dolby.5-1', title: '全景声', 'title:en': 'Atmos', detail: '5.1' }, { id: 'master', title: '母带', like: 'hires' }],"
        install("return { url: 'https://a.example.com/' + quality, quality: request.reason === 'play' ? undefined : 'standard', available: song.id === '1' ? ['standard', 'master'] : null }", levels)
        val stream = audio.resolve(song, "mod:master")
        assertEquals("https://a.example.com/master", ModTestHarness.plain(stream.url))
        assertEquals("mod:master", stream.quality)
        assertEquals(ModSongRef(ID, "1").cacheKey("mod:master"), stream.cacheKey)
        assertEquals("the song has only two levels", listOf(ModLevelOption("standard"), ModLevelOption("mod:master", "母带")), stream.choices)
        assertEquals("母带", stream.audioInfo().qualityLabel)
        val used = audio.resolve(song, "mod:dolby.5-1")
        assertTrue("the level in use is always listed", used.choices.contains(ModLevelOption("mod:dolby.5-1", "全景声", "5.1")))
        assertEquals("the mod says what it really gave", "standard", audio.resolve(song, "mod:master", ModUrlRequest(ModUrlReason.Next)).quality)
        assertEquals("a level that is gone is an ordinary one", "standard", audio.resolve(song, "mod:gone").quality)
    }

    @Test
    fun aBadLevelIdIsSaidAtOnce() = runBlocking {
        install("return ''", "qualities: [{ id: 'a b', title: 'x' }],")
        val said = checkNotNull(harness.manager.find(ID)).haltMessage
        assertTrue(said, "quality id" in said)
    }

    @Test
    fun levelsAreReadCarefully() {
        fun levels(ids: List<String>, vararg named: ModQualityLevel) = ModLevels.of(ModSourceSpec("d", qualities = ids, levels = named.toList()))
        assertEquals("written the wrong way round", listOf("lossless", "high"), levels(listOf("lossless", "high")).candidates("jymaster").map { it.id })
        assertEquals("only what was asked for", listOf("high"), ModLevels.of(null).candidates("exhigh").map { it.id })
        assertEquals("nothing lower is there", listOf("lossless"), levels(listOf("lossless", "hires")).candidates("standard").map { it.id })
        val own = levels(
            listOf("low", "standard", "b", "c", "odd id", "unnamed"),
            ModQualityLevel("low", "Low"), ModQualityLevel("b", "B", like = "high"), ModQualityLevel("c", "C\nC", " ", like = "high"), ModQualityLevel("odd id", "x")
        )
        assertEquals(listOf("low", "standard", "b", "c"), own.all.map { it.id })
        assertEquals("the general setting picks the closest", "b", own.candidates("lossless").first().id)
        assertEquals("a common level comes first", "standard", own.candidates("standard").first().id)
        assertEquals("C C" to null, own.find("c")?.let { it.title to it.detail })
        assertEquals("unknown levels count like the one below", ModQuality.Standard, own.find("low")?.like)
        assertEquals("the closest below first, what is above last", listOf("standard", "lossless", "hires"), ModLevels.of(null).others("exhigh"))
        assertTrue("levels of its own are among them", own.others("lossless").containsAll(listOf("low", "b", "c").map { own.find(it)!!.key }))
        assertEquals(16, levels((1..40).map { "q$it" }, *(1..40).map { ModQualityLevel("q$it", "Q$it") }.toTypedArray()).all.size)
    }

    @Test
    fun previewsNoticesAndFilesAreRead() = runBlocking {
        install(
            """
            return {
              url: 'https://a.example.com/x', preview: { startMs: 1000, endMs: 31000 }, notice: { text: 'A clip', action: { title: 'More', url: 'https://b.example.org' } },
              expiresInMs: 60000, size: 1234, fileId: 'f1', md5: 'D41D8CD98F00B204E9800998ECF8427E', bitrateKbps: 900, sampleRateHz: 48000, bitDepth: 24, codec: 'FLAC',
            }
            """
        )
        val stream = audio.resolve(song, "standard")
        assertEquals(ModPreview(1_000, 31_000), stream.preview)
        assertEquals("A clip" to ModAction(ID, "More", url = "https://b.example.org"), stream.notice to stream.action)
        assertEquals(ModFileInfo("f1", 1_234, "d41d8cd98f00b204e9800998ecf8427e", 60_000), stream.file)
        assertEquals(ModAudioFormat("FLAC", 900, 48_000, 24), stream.format)

        install("return { url: 'https://a.example.com/x', preview: true, notice: 'A clip', size: -1, fileId: ' ', md5: 'x', expiresInMs: 0, bitrateKbps: 1e9, codec: '' }")
        audio.resolve(song, "standard").let {
            assertEquals(ModPreview() to "A clip", it.preview to it.notice)
            assertEquals("nonsense is left out", ModFileInfo() to ModAudioFormat(), it.file to it.format)
        }

        install("return 'https://a.example.com/x'")
        audio.resolve(song, "standard").let {
            assertEquals("old mods answer as before", listOf(null, null, null, emptyList<ModLevelOption>()), listOf(it.preview, it.notice, it.action, it.choices))
        }
    }

    @Test
    fun theModLearnsWhyItIsAsked() = runBlocking {
        install("console.log(JSON.stringify(request)); return 'https://a.example.com/x?token=1'")
        suspend fun asked(request: ModUrlRequest): String {
            harness.manager.logs.clear(ID)
            audio.resolve(song, "standard", request)
            return harness.log(ID)
        }
        assertEquals("""{"reason":"play","network":"wifi","rejected":null}""", asked(ModUrlRequest()))
        network = null
        val refresh = ModUrlRequest(ModUrlReason.Refresh, ModRejectedUrl("https://a.example.com/x?token=1#neri-mod=$ID", 403))
        assertEquals("""{"reason":"refresh","network":null,"rejected":{"url":"https://a.example.com/x?token=1","status":403}}""", asked(refresh))
        val foreign = ModUrlRequest(ModUrlReason.Download, ModRejectedUrl("https://other.example.com/?secret=1", null))
        assertEquals("addresses it did not give stay unknown to it", """{"reason":"download","network":null,"rejected":null}""", asked(foreign))
    }

    @Test
    fun aBrokenConnectionIsNotTheFaultOfTheSong() = runBlocking {
        install("throw Object.assign(new Error('offline'), { code: 'network' })")
        assertTrue(failure() is ModNetworkException)
        install("throw new Error('bug')")
        assertTrue(failure() is ModCallException)
    }

    @Test
    fun qualityIsPickedPerModAndPerUse() = runBlocking {
        val levels = "qualities: ['standard', { id: 'master', title: 'Master' }],"
        install("return 'https://a.example.com/x'", levels)
        assertEquals("exhigh", audio.qualityFor(song, "exhigh", ModQualityUse.Stream))
        audio.chooseQuality(song, "mod:master", ModQualityUse.Stream)
        audio.chooseQuality(song, "standard", ModQualityUse.Cellular)
        audio.chooseQuality(song, "mod:nothing", ModQualityUse.Download)
        assertEquals(listOf("mod:master", "standard", "exhigh"), ModQualityUse.entries.map { audio.qualityFor(song, "exhigh", it) })

        install("return 'https://a.example.com/y'", levels)
        assertEquals("an update keeps the choice", "mod:master", audio.qualityFor(song, "exhigh", ModQualityUse.Stream))
        install("return 'https://a.example.com/y'", "qualities: ['standard'],")
        assertEquals("the level is gone", "exhigh", audio.qualityFor(song, "exhigh", ModQualityUse.Stream))
        harness.manager.setQuality(ID, ModQualityUse.Stream, null)
        assertNull(harness.manager.find(ID)?.quality?.stream)

        val other = song.copy(mediaUri = null, audioId = "2")
        audio.chooseQuality(other, "standard", ModQualityUse.Stream)
        assertEquals("exhigh", audio.qualityFor(other, "exhigh", ModQualityUse.Stream))
    }

    @Test
    fun aDownloadCanChooseAmongTheLevelsOfTheMod() = runBlocking {
        suspend fun levels(general: String = "exhigh") = audio.levelsFor(song, general, ModQualityUse.Download)
        install("return 'https://a.example.com/x'", "qualities: ['standard', { id: 'master', title: 'Master', detail: '24 bit' }],")
        val own = checkNotNull(levels())
        assertEquals(listOf(ID, "Demo", "standard"), listOf(own.modId, own.name, own.current))
        assertEquals(listOf(ModLevelOption("standard"), ModLevelOption("mod:master", "Master", "24 bit")), own.options)
        audio.chooseQuality(song, "mod:master", ModQualityUse.Download)
        assertEquals("mod:master", levels()?.current)

        install("return 'https://a.example.com/x'", "qualities: ['standard'],")
        assertNull("one level is no choice", levels())
        install("return 'https://a.example.com/x'")
        assertEquals(listOf("standard", "exhigh", "lossless", "hires"), levels()?.options?.map { it.key })
        assertEquals("hires", levels("jymaster")?.current)

        assertNull(audio.levelsFor(song.copy(mediaUri = null), "exhigh", ModQualityUse.Download))
        harness.manager.setEnabled(ID, false)
        assertNull("the mod is off", levels())
    }

    @Test
    fun homeServersWorkWithoutTheInternet() = runBlocking {
        install("return 'https://a.example.com/x'")
        assertFalse(audio.worksOffline(song))
        install("return 'https://a.example.com/x'", "", "network.lan")
        assertTrue(audio.worksOffline(song))
        assertFalse(audio.worksOffline(song.copy(mediaUri = null)))
    }

    @Test
    fun theModOfThePlayingAndTheNextSongKeepsRunning() = runBlocking {
        install("return 'https://a.example.com/x'")
        val usual = harness.manager.idleMillis(ID)
        assertTrue(usual < Long.MAX_VALUE)
        harness.services.upcoming = listOf(harness.services.song, song)
        assertEquals(Long.MAX_VALUE, harness.manager.idleMillis(ID))
        harness.services.upcoming = listOf(harness.services.song)
        assertEquals(usual, harness.manager.idleMillis(ID))
    }

    @Test
    fun theLevelOfAPlayingSongIsKnown() = runBlocking {
        install("return 'https://a.example.com/x'", "qualities: ['standard', { id: 'master', title: 'Master', like: 'hires' }],")
        assertEquals("master" to ModQuality.HiRes, harness.manager.levelOf(song, "mod:master")?.let { it.id to it.like })
        assertNull(harness.manager.levelOf(song, null))
        assertNull(harness.manager.levelOf(harness.services.song, "standard"))
    }
}
