package moe.ouom.neriplayer.ui.screen.mod.place

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModBarButton
import moe.ouom.neriplayer.mod.manifest.ModCard
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTab
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPaging
import moe.ouom.neriplayer.mod.page.PageCover
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.PlacedCard
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.cardBlocks
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 菜单、按钮和卡片放在哪里、什么时候算有 */
class ModPlaceRulesTest {
    private val playlist = ModSubject.Collection(ModSubject.PLAYLIST, "netease", "1", "歌单")
    private val album = playlist.copy(kind = ModSubject.ALBUM)
    private val song = SongItem(1, "晴天", "", "", 0, 1, null, channelId = "netease", audioId = "1")
    private val granted = setOf("ui.menu", "ui.bar", "ui.page", "source")

    private fun mod(contributions: ModContributions, grants: Set<String> = granted) = InstalledMod(
        ModManifest("a.b", ModKind.Neri, "演示", permissions = granted.toList()), "1", enabled = true, grants = grants, contributions = contributions
    )

    private fun menu(vararg targets: String, sources: List<String> = emptyList()) =
        ModMenuItem(targets.joinToString("+"), "对${targets.joinToString("、")}做点什么", sources = sources, targets = targets.toList())

    @Test
    fun nothingListensUntilAModHasSomethingForThatMenu() {
        assertNull(modMenuTable(emptyList()))
        assertNull("a song menu is there anyway", modMenuTable(listOf(mod(ModContributions(menu = listOf(menu("song")))))))
        val both = mod(ModContributions(menu = listOf(menu("song"), menu("playlist", sources = listOf("netease")))))
        val table = checkNotNull(modMenuTable(listOf(both)))
        assertTrue(table.wants(playlist))
        assertFalse("another platform", table.wants(playlist.copy(platform = "local")))
        assertFalse(table.wants(album) || table.wants(null) || table.wantsSongs)
        assertNull(modMenuTable(listOf(both.copy(enabled = false))))
        assertNull(modMenuTable(listOf(both.copy(grants = granted - "ui.menu"))))
    }

    @Test
    fun severalSongsAlsoGoIntoThePlaylistsOfAMod() {
        val asking = checkNotNull(modMenuTable(listOf(mod(ModContributions(menu = listOf(menu("songs")))))))
        assertTrue(asking.wantsSongs && asking.wants(ModSubject.Songs(listOf(song))))
        assertFalse("nothing is picked yet", asking.wants(ModSubject.Songs(emptyList())))
        val taking = checkNotNull(modMenuTable(listOf(mod(ModContributions(source = ModSourceSpec("演示", methods = listOf("playlists", "add")))))))
        assertTrue(taking.wantsSongs && taking.wants(ModSubject.Songs(listOf(song))))
        assertFalse(taking.wants(playlist))
    }

    @Test
    fun theMenuRemembersWhatItIsAboutWhileItCloses() {
        val desk = ModMenuDesk(ModMenuTable(listOf(menu("playlist")), takesSongs = false))
        desk.open(null, Rect.Zero)
        assertFalse(desk.expanded)
        desk.open(playlist, Rect(1f, 2f, 3f, 4f))
        assertEquals(Triple(true, playlist, 2f), Triple(desk.expanded, desk.subject, desk.anchor.top))
        desk.close()
        assertEquals(false to playlist, desk.expanded to desk.subject)
        assertTrue(desk.wants(playlist) && !desk.wantsSongs)
    }

    @Test
    fun aDetailPageHasOneExtraSlot() {
        fun button(id: String, place: String) = ModBarButton(id, place, id)
        val buttons = listOf(button("算时长", "playlist.top"), button("别处", "album.top"))
        val only = subjectActions(listOf(mod(ModContributions(buttons = buttons))), playlist)
        assertEquals(listOf("算时长") to 1, only.buttons.map { it.button.title } to only.shown)
        val both = subjectActions(listOf(mod(ModContributions(buttons = buttons, menu = listOf(menu("playlist"), menu("song"))))), playlist)
        assertEquals("words of the menu are shown, not just an icon", 0, both.shown)
        assertEquals(listOf("playlist"), both.menu.map { it.item.id })
        assertTrue(subjectActions(listOf(mod(ModContributions(menu = listOf(menu("song"))))), playlist).isEmpty)
        assertTrue(subjectActions(listOf(mod(ModContributions(menu = listOf(menu("playlist"))), grants = emptySet())), playlist).isEmpty)
    }

    @Test
    fun theOwnButtonsOfThePlayerNeverMakeRoom() {
        assertTrue(hasRoomForModButton(240.dp, 48.dp, ownButtons = 4))
        assertFalse(hasRoomForModButton(230.dp, 48.dp, ownButtons = 4))
    }

    @Test
    fun aCardOnlyShowsTheBeginning() {
        val rows = List(9) { PageRow("$it", "第 $it 首") }
        val covers = List(30) { PageCover("$it", "专辑 $it") }
        val blocks = listOf(
            ListBlock("l", rows, ModPaging(1L)), CoversBlock("g", "covers", covers, grid = true), CoversBlock("s", "covers", covers), HeadingBlock("h", "标题"), HeadingBlock("x", "放不下")
        )
        val short = cardBlocks(blocks)
        assertEquals(listOf("l", "g", "s", "h"), short.map { it.key })
        assertEquals(rows.take(5), (short[0] as ListBlock).items)
        assertNull("a card never loads the next page", (short[0] as ListBlock).paging)
        assertEquals(listOf(6, 20), short.filterIsInstance<CoversBlock>().map { it.items.size })
        val songs = List(12) { song.copy(id = it + 10L) }
        val lists = cardBlocks(listOf(SongsBlock("down", songs), SongsBlock("columns", songs, rows = 3), SongsBlock("pages", songs, paged = true)))
        assertEquals("what slides sideways has room for more", listOf(5, 12, 12), lists.map { (it as SongsBlock).items.size })
    }

    @Test
    fun aCardIsLoadedAgainOnlyForAnotherThing() {
        val card = PlacedCard("a.b", "演示", "today", null, ModPageTarget("report"))
        val key = cardKey("playlist", card, playlist)
        assertEquals("a count that came later changes nothing", key, cardKey("playlist", card, playlist.copy(title = "改了名", songCount = 3)))
        assertNotEquals("the title was not there yet", key, cardKey("playlist", card, playlist.copy(title = "")))
        assertNotEquals(key, cardKey("playlist", card, playlist.copy(id = "2")))
        assertNotEquals(key, cardKey("playlist", card.copy(id = "other"), playlist))
        assertNotEquals("the same id in another account", cardKey("playlist", card, playlist, 1L), cardKey("playlist", card, playlist, 2L))
        assertNotEquals(cardKey("player", card, ModSubject.Song(song)), cardKey("player", card, ModSubject.Song(song.copy(id = 2, audioId = "2"))))
        assertEquals("" to true, identityOf(null) to identityOf(ModSubject.Songs(listOf(song))).isNotEmpty())
    }

    @Test
    fun cardsOutOfSightAreForgottenOldestFirst() {
        val desk = ModCardDesk()
        val link = ModPageLink("a.b", ModPageTarget("report"))
        val kept = desk.of("held") { link }.also(desk::hold)
        val first = desk.of("0") { link }
        for (index in 0..ModCardDesk.MAX_IDLE) desk.of("$index") { link }.also(desk::hold).also(desk::release)
        assertEquals("the ones being looked at do not count", ModCardDesk.MAX_IDLE + 1, desk.size)
        assertSame(kept, desk.of("held") { error("it is still there") })
        assertNotSame(first, desk.of("0") { link })
    }

    @Test
    fun theNextSongDoesNotLoseItsCards() {
        val desk = ModCardDesk()
        val link = ModPageLink("a.b", ModPageTarget("report"))
        val before = List(6) { index -> desk.of("before$index") { link }.also(desk::hold) }
        val next = List(6) { index -> desk.of("next$index") { link } }
        before.forEach(desk::release)
        next.forEach(desk::hold)
        assertEquals(next, List(6) { index -> desk.of("next$index") { error("it was just made") } })
        assertEquals(6 + ModCardDesk.MAX_IDLE, desk.size)
    }

    @Test
    fun anEmptyCardOnHomeLeavesNoGap() {
        assertEquals(12.dp, homeGridTop(12.dp, 10.dp, hasCards = false))
        assertEquals(2.dp, homeGridTop(12.dp, 10.dp, hasCards = true))
        assertEquals(0.dp, homeGridTop(8.dp, 16.dp, hasCards = true))
    }

    @Test
    fun cardsStayWhenTheListHasNowhereToScroll() {
        val header = object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource) = available
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available
        }
        var more = false
        val cards = ScrollingCards(header) { more }
        val up = Offset(0f, -20f)
        assertEquals(Offset.Zero, cards.onPreScroll(up, NestedScrollSource.UserInput))
        assertEquals("they can always be pulled back", up, cards.onPostScroll(Offset.Zero, up, NestedScrollSource.UserInput))
        more = true
        assertEquals(up, cards.onPreScroll(up, NestedScrollSource.UserInput))
    }

    @Test
    fun theDetailsSayWhereAModShowsUp() {
        val shown = mod(
            ModContributions(
                menu = listOf(menu("song", "playlist")), pages = listOf(ModPageSpec("report", "听歌报告")),
                buttons = listOf(ModBarButton("b", "home.top", "打开报告"), ModBarButton("p", "player.top", "这首歌")),
                tabs = listOf(ModPageTab("t", "library", ModPageTarget("report"))),
                cards = listOf(ModCard("c", "home", ModPageTarget("report")), ModCard("d", "artist", ModPageTarget("report"), "常听"))
            )
        )
        assertEquals(
            listOf(
                AppR.string.nav_home to listOf("打开报告", "听歌报告"), AppR.string.nav_library to listOf("听歌报告"),
                CoreCommonR.string.player_now_playing to listOf("这首歌"), CoreCommonR.string.explore_search_type_song to listOf("对song、playlist做点什么"),
                CoreCommonR.string.explore_search_type_playlist to listOf("对song、playlist做点什么"), CoreCommonR.string.explore_search_type_artist to listOf("常听")
            ),
            modWhereabouts(shown).map { it.place to it.titles }
        )
        assertTrue(modWhereabouts(shown.copy(enabled = false)).isEmpty())
        assertEquals(listOf(AppR.string.nav_home, AppR.string.nav_library), modWhereabouts(shown.copy(grants = setOf("ui.bar", "ui.page"))).map { it.place }.take(2))
    }
}
