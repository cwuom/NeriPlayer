package moe.ouom.neriplayer.kmp

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.kmp.app.Hearts
import moe.ouom.neriplayer.kmp.jdk.readText
import moe.ouom.neriplayer.kmp.mod.ModFieldKind
import moe.ouom.neriplayer.kmp.mod.ModHaltNews
import moe.ouom.neriplayer.kmp.mod.ModNotice
import moe.ouom.neriplayer.kmp.mod.ModNoticeKind
import moe.ouom.neriplayer.kmp.mod.ModQuestionKind
import moe.ouom.neriplayer.kmp.mod.ModScene
import moe.ouom.neriplayer.kmp.mod.ModTroubleKind
import moe.ouom.neriplayer.kmp.mod.WebCookie
import moe.ouom.neriplayer.kmp.mod.modsInUseAtCrash
import moe.ouom.neriplayer.kmp.mod.turnOffAllMods
import moe.ouom.neriplayer.kmp.mod.turnOffSuspectedMods
import moe.ouom.neriplayer.kmp.model.Platform

/** 用真正的脚本引擎跑一遍应用会走的路：安装、开关、权限、设置、菜单、弹窗和登录 */
internal class ModsTest : ModTestCase() {
    @Test
    fun theBundledModsAreListedAndCanBeTurnedOn() = withMods {
        assertEquals(11, shown.size)
        assertTrue(shown.all { it.isBundled && it.haltReason == null })
        assertEquals(setOf("neri.lx", "neri.festival"), shown.filter { it.isOn }.map { it.id }.toSet())
        assertTrue(mod("neri.lx").isScriptHost)
        assertTrue(shown.all { it.look.shapes.isNotEmpty() && it.name.any { letter -> letter.code > 0x4E00 } })
        core.mods.setOn("neri.snow", true)
        until("snow is on") { mod("neri.snow").isRunning }
        assertEquals(emptyList(), core.mods.logs("neri.snow").filter { it.isError })
        assertTrue(core.mods.files("neri.snow").text("mod.js").contains("neri.snow"))
    }

    @Test
    fun anInstalledModRunsWithTheRightsTheUserGave() = withMods {
        val candidate = read(COUNTER)
        assertEquals("计数器", candidate.info.name)
        assertEquals(listOf("library.write"), candidate.info.rights.filter { it.isRisky }.map { it.id })
        assertFalse(candidate.info.rights.first { it.id == "library.write" }.isGranted)
        val id = install(COUNTER)
        assertEquals(listOf("记一下", "建歌单"), core.mods.menu(core.mods.about(song("186016"))).map { it.title })

        core.mods.runMenu(core.mods.menu(core.mods.about(song("186016")))[0], core.mods.about(song("186016")))
        until("the mod says something") { surface.notices.isNotEmpty() }
        assertEquals(ModNotice(ModNoticeKind.MESSAGE, "计数器", "你好 歌 186016 1"), surface.notices.single())

        core.mods.setText(id, "greeting", "晚安")
        until("the setting is saved") { core.mods.fields(id).first { it.key == "greeting" }.text == "晚安" }
        core.mods.runMenu(core.mods.menu(core.mods.about(song("186016")))[0], core.mods.about(song("186016")))
        until("the mod answers again") { surface.notices.size == 2 }
        assertEquals("晚安 歌 186016 2", surface.notices.last().text)

        // 没给的权限先问用户，不同意就用不了，也说得清缺的是哪一项
        core.mods.runMenu(core.mods.menu(core.mods.about(song("186016")))[1], core.mods.about(song("186016")))
        until("the user is asked for the right") { surface.question?.kind == ModQuestionKind.GRANT_RIGHT }
        assertEquals("library.write", surface.question!!.right)
        surface.question!!.dismiss()
        until("the refusal is shown") { surface.notices.size == 3 }
        assertEquals(ModTroubleKind.MISSING_PERMISSION to "library.write", surface.notices.last().trouble!!.let { it.kind to it.detail })
        assertTrue(core.playlists().none { it.name == "模组歌单" })
        core.mods.setGranted(id, "library.write", true)
        until("the right is given") { mod(id).rights.first { it.id == "library.write" }.isGranted }
        core.mods.runMenu(core.mods.menu(core.mods.about(song("186016")))[1], core.mods.about(song("186016")))
        until("the playlist appears") { core.playlists().any { it.name == "模组歌单" && it.songCount == 1 } }

        core.mods.uninstall(id)
        until("the mod is gone") { shown.none { it.id == id } }
        assertEquals(emptyList(), core.mods.menu(core.mods.about(song("186016"))))
    }

    @Test
    fun aQuestionWaitsForTheUser() = withMods {
        install(ASKING)
        val entry = core.mods.menu(core.mods.about(song("1"))).single()
        core.mods.runMenu(entry, core.mods.about(song("1")))
        until("the question is shown") { surface.question != null }
        val question = surface.question!!
        assertEquals(ModQuestionKind.DIALOG to "选一个", question.kind to question.title)
        assertEquals(listOf(ModFieldKind.TEXT, ModFieldKind.TOGGLE), question.parts.mapNotNull { it.field?.kind })
        question.setText("name", "夜")
        question.setSwitch("loud", true)
        question.confirm()
        until("the answer arrives") { surface.notices.isNotEmpty() }
        assertEquals("夜 true", surface.notices.single().text)
        assertNull(surface.question)

        // 用户点了取消，模组拿到的是空，不算出错
        core.mods.runMenu(entry, core.mods.about(song("1")))
        until("the question is shown again") { surface.question != null }
        surface.question!!.dismiss()
        until("the mod hears it was dismissed") { surface.notices.size == 2 }
        assertEquals("没有回答", surface.notices.last().text)
    }

    @Test
    fun badScriptsAndPlainAddressesAreRefused() = withMods {
        assertEquals(ModTroubleKind.NO_HEADER, trouble { read("console.log(1)") })
        assertEquals(ModTroubleKind.UNKNOWN_PERMISSION, trouble { read(COUNTER.replace("@permission storage", "@permission files")) })
        assertEquals(ModTroubleKind.BAD_ID, trouble { read(COUNTER.replace("@id com.example.counter", "@id neri.snow")) })
        assertEquals(ModTroubleKind.INSECURE_ADDRESS, trouble { core.mods.readLink("http://example.com/mod.js") })
        assertEquals(ModTroubleKind.INSECURE_ADDRESS, trouble { core.mods.readLink("example") })
        assertTrue(shown.all { it.isBundled })
    }

    @Test
    fun aSourceSignsInAndKeepsItsSessionInTheVault() = withMods {
        val id = install(SOURCE, "account")
        until("the login form is known") { mod(id).login != null }
        val login = assertNotNull(mod(id).login)
        assertEquals(listOf("server", "user", "password"), login.inputs.map { it.key })
        assertEquals(ModTroubleKind.BAD_SERVER, trouble { core.mods.logins.signIn(id, mapOf("server" to "not a server", "user" to "a", "password" to "b")) })
        core.mods.logins.signIn(id, mapOf("server" to "nas.example.com:4533", "user" to "小音", "password" to "secret"))
        until("the account is shown") { mod(id).login?.accountName == "小音" }
        assertTrue("nas.example.com:4533" in mod(id).hosts)
        assertEquals("""{"token":"https://nas.example.com:4533/secret"}""", secrets["mod_session_$id"])
        core.mods.logins.signOut(id)
        until("the account is gone") { mod(id).login?.accountName == null }
        assertNull(secrets["mod_session_$id"])
        assertTrue(mod(id).hosts.none { "nas" in it })
    }

    @Test
    fun aLoginPageOnlyHandsOverCookiesOfDeclaredSites() = withMods {
        val id = install(SOURCE, "account")
        val page = assertNotNull(core.mods.logins.webPage(id))
        assertTrue(page.mayOpen("https://passport.other.com/login"))
        assertFalse(page.mayOpen("http://music.example.com/"))
        assertEquals("https://music.example.com/", page.secured("http://music.example.com/"))
        listOf("https://192.168.1.1/", "https://localhost/", "https://[::1]/", "https://router.local/").forEach { assertFalse(page.mayOpen(it), it) }
        val cookies = page.readable(
            listOf("https://passport.other.com/login", "https://music.example.com/user/home"),
            listOf(
                WebCookie("sid", "1", ".example.com", "/"), WebCookie("home", "2", "music.example.com", "/user"),
                WebCookie("other", "3", "passport.other.com", "/"), WebCookie("evil", "4", "notexample.com", "/")
            )
        )
        assertEquals(mapOf("sid" to "1", "home" to "2"), cookies)
        assertTrue(page.isDone(cookies))
        assertFalse(page.isDone(mapOf("home" to "2")))
        assertEquals(mapOf("sid" to "1"), page.proof(cookies), "网站自己加的那些变了，不算重新登录")
        core.mods.logins.finishWeb(id, cookies, "https://music.example.com/user/home", "Test")
        until("the account is shown") { mod(id).login?.accountName == "网页 1" }
    }

    @Test
    fun safeModeTurnsEverythingOffWithoutRunningAnything() {
        withMods {
            core.mods.setOn("neri.snow", true)
            until("the switch is saved") { File("$folder/home/mods/index.json").readText().split("\"enabled\":true").size == 4 }
            // 关掉应用再开。上一轮还在后台运行的话，会把开关又写回去
            core.scope.coroutineContext.job.cancelAndJoin()
        }
        assertEquals(3, turnOffAllMods("$folder/home"))
        withMods { assertEquals(emptyList(), shown.filter { it.isOn }.map { it.id }) }
    }

    /** 应用在用着模组的效果时没了，安全模式里说得出是哪几个，也能只关掉它们 */
    @Test
    fun safeModeNamesTheModsInUseWhenTheAppWentDown() {
        val home = "$folder/home"
        assertEquals(emptyList(), modsInUseAtCrash(home))
        withMods {
            core.mods.setOn("neri.snow", true)
            var scene: ModScene? = null
            val watching = core.mods.visuals.observe { scene = it }
            until("the snow is drawn") { scene?.overlay.orEmpty().isNotEmpty() }
            val layer = scene!!.overlay.single()
            assertNotNull(core.mods.visuals.prepare(layer))
            assertTrue("neri.snow" in File("$home/mods/running.json").readText(), "it is written down before the first frame")
            watching.cancel()
            core.scope.coroutineContext.job.cancelAndJoin()
            // 真的重开时内存里什么也不剩，这里还是同一个进程，自己收一下。磁盘上的不会再变
            core.mods.visuals.left(layer)
        }
        val names = modsInUseAtCrash(home)
        assertEquals(1, names.size)
        assertEquals(1, turnOffSuspectedMods(home))
        assertEquals(emptyList(), modsInUseAtCrash(home), "it is off already")
        withMods {
            assertEquals(2, shown.count { it.isOn }, "only that one was turned off")
            until("the old record is gone") { File("$home/mods/running.json").let { !it.exists() || "neri.snow" !in it.readText() } }
        }
        assertEquals(emptyList(), modsInUseAtCrash(home), "a normal launch settles it")
    }

    /** 一再出错的模组停用以后要告诉用户，看过了就不再说 */
    @Test
    fun aModThatKeepsFailingIsTurnedOffAndTheUserIsTold() = withMods {
        var news: ModHaltNews? = null
        val watching = core.mods.observeHalts { news = it }
        val id = install(GREEDY)
        val subject = core.mods.about(song("186016"))
        repeat(3) { attempt ->
            until("the menu is back") { core.mods.menu(subject).isNotEmpty() }
            core.mods.runMenu(core.mods.menu(subject).single(), subject)
            until("failure ${attempt + 1}") { surface.notices.size > attempt }
        }
        until("the user is told") { news?.names == listOf("吃内存") }
        assertFalse(mod(id).isOn)
        core.mods.haltsSeen(news!!)
        until("it is not said again") { news == null }
        assertNotNull(mod(id).haltReason, "it stays off")
        watching.cancel()
    }

    @Test
    fun aFavoriteSetByAModShowsUpRightAway() = withMods {
        val id = install(LIKING, "library.write")
        var hearts = Hearts()
        val watching = core.observeFavorites { hearts = it }
        core.mods.runMenu(core.mods.menu(core.mods.about(song("7"))).single(), core.mods.about(song("7")))
        until("the heart is filled") { hearts.contains(song("7")) }
        assertEquals(emptyList(), core.mods.logs(id).filter { it.isError })
        watching.cancel()
    }

    /** 只收藏到网易云时，只能改歌单的模组改的是本机那份，账号里的红心不受影响 */
    @Test
    fun aModThatMayOnlyEditTheLibraryNeverTouchesTheAccount() = withMods {
        answer = """{"code":200,"account":{"id":9},"profile":{"userId":9,"nickname":"听众"},"ids":[7]}"""
        core.signIn(Platform.NETEASE, mapOf("MUSIC_U" to "test"))
        core.setFavoriteTarget(FavoriteTarget.NETEASE)
        val id = install(LIKING, "library.write")
        fun likes() = http.requests.count { "/radio/like" in it.url }
        core.mods.runMenu(core.mods.menu(core.mods.about(song("7"))).single(), core.mods.about(song("7")))
        until("the song is in the local list") { song("7").key in core.localFavoriteKeys() }
        assertEquals(emptyList(), core.mods.logs(id).filter { it.isError })
        assertEquals(0, likes())
        // 用户自己点的才会到账号里
        core.setFavorite(song("7"), false)
        assertEquals(1, likes())
    }

    private companion object {
        val COUNTER = """
            /**
             * @neri 1
             * @id com.example.counter
             * @name 计数器
             * @version 1.0.0
             * @permission ui.menu
             * @permission ui.toast
             * @permission storage
             * @permission library.write
             * @setting {"key":"greeting","type":"text","title":"问候语","default":"你好"}
             */
            neri.menu({ id: 'count', title: '记一下', onClick: async (song) => {
              const count = ((await neri.storage.get('count')) ?? 0) + 1
              await neri.storage.set('count', count)
              await neri.ui.toast(neri.settings.get('greeting') + ' ' + song.title + ' ' + count)
            } })
            neri.menu({ id: 'save', title: '建歌单', onClick: async (song) => { await neri.library.create('模组歌单', [song]) } })
        """.trimIndent()
        val GREEDY = """
            /**
             * @neri 1
             * @id com.example.greedy
             * @name 吃内存
             * @permission ui.menu
             */
            neri.menu({ id: 'eat', title: '吃', onClick: () => { const all = []; for (;;) all.push(new Array(100000).fill(1)) } })
        """.trimIndent()
        val ASKING = """
            /**
             * @neri 1
             * @id com.example.asking
             * @name 提问
             * @permission ui.menu
             * @permission ui.toast
             * @permission ui.dialog
             */
            neri.menu({ id: 'ask', title: '问我', onClick: async () => {
              const answer = await neri.ui.dialog({ title: '选一个', fields: [
                { key: 'name', type: 'text', title: '名字' }, { key: 'loud', type: 'switch', title: '大声', default: false }] })
              await neri.ui.toast(answer ? answer.name + ' ' + answer.loud : '没有回答')
            } })
        """.trimIndent()
        val SOURCE = """
            /**
             * @neri 1
             * @id com.example.source
             * @name 示例音源
             * @permission network *.example.com
             * @permission source
             * @permission account
             */
            neri.source({
              name: '示例',
              login: {
                fields: [{ key: 'server', title: '服务器', type: 'server' }, { key: 'user', title: '用户名' }, { key: 'password', title: '密码', type: 'password' }],
                submit: async (values) => ({ name: values.user, session: { token: values.server + '/' + values.password } }),
                web: { url: 'https://music.example.com/login', done: ['sid'], finish: async (page) => ({ name: '网页 ' + page.cookies.sid, session: { sid: page.cookies.sid } }) }
              },
              search: async () => []
            })
        """.trimIndent()
        val LIKING = """
            /**
             * @neri 1
             * @id com.example.liking
             * @name 喜欢
             * @permission ui.menu
             * @permission library.write
             */
            neri.menu({ id: 'like', title: '喜欢', onClick: async (song) => { await neri.library.setFavorite(song, true) } })
        """.trimIndent()
    }
}
