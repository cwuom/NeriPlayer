package moe.ouom.neriplayer.ui.screen.mod.place

import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.modCard
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSectionIntro

/** 应用里的一处。[menus] 是说这一处的菜单属于哪几种东西 */
private enum class AppPlace(val id: String, @param:StringRes val title: Int, val icon: ImageVector, val menus: List<String> = emptyList()) {
    Home(ModCardPlaces.HOME, AppR.string.nav_home, Icons.Outlined.Home),
    Library(ModCardPlaces.LIBRARY, AppR.string.nav_library, Icons.Outlined.LibraryMusic),
    Explore(ModCardPlaces.EXPLORE, AppR.string.nav_explore, Icons.Outlined.Explore),
    Player(ModCardPlaces.PLAYER, CoreCommonR.string.player_now_playing, Icons.Outlined.PlayCircleOutline),
    Songs("", CoreCommonR.string.explore_search_type_song, Icons.Outlined.MusicNote, listOf(ModSubject.SONG, ModSubject.SONGS)),
    Playlists(
        ModSubject.PLAYLIST, CoreCommonR.string.explore_search_type_playlist, Icons.AutoMirrored.Outlined.QueueMusic, listOf(ModSubject.PLAYLIST)
    ),
    Albums(ModSubject.ALBUM, CoreCommonR.string.server_tab_albums, Icons.Outlined.Album, listOf(ModSubject.ALBUM)),
    Artists(ModSubject.ARTIST, CoreCommonR.string.explore_search_type_artist, Icons.Outlined.Person, listOf(ModSubject.ARTIST)),
    Settings(ModCardPlaces.SETTINGS, AppR.string.nav_settings, Icons.Outlined.Settings)
}

internal class ModWhereabout(@param:StringRes val place: Int, val icon: ImageVector, val titles: List<String>)

/** 这个模组现在在应用里哪些地方放了东西。关掉或者收回权限以后就没有了 */
internal fun modWhereabouts(mod: InstalledMod): List<ModWhereabout> {
    val menu = if (mod.running && mod.isGranted(ModPermission.Menu)) mod.contributions.menu else emptyList()
    val pages = ModBars.pages(mod).associate { it.id to it.title }
    return AppPlace.entries.mapNotNull { place ->
        val titles = ModBars.buttons(listOf(mod), ModBars.topOf(place.id)).map { it.button.title } +
            ModBars.tabs(listOf(mod), place.id).map { it.title } +
            ModBars.cards(listOf(mod), place.id).map { it.title ?: pages[it.target.page].orEmpty() } +
            menu.filter { item -> item.targets.any(place.menus::contains) }.map { it.title }
        ModWhereabout(place.title, place.icon, titles.filter(String::isNotBlank).distinct()).takeIf { it.titles.isNotEmpty() }
    }
}

/** 装上以后想知道它藏在哪里，看这里就行，不用一页一页去找 */
internal fun LazyListScope.modWhereaboutsCard(mod: InstalledMod) {
    val places = modWhereabouts(mod)
    if (places.isNotEmpty()) modCard("places") {
        MiuixSettingsSectionIntro(stringResource(CoreCommonR.string.mod_places_title))
        places.forEach { ModRow(stringResource(it.place), description = it.titles.joinToString(" · "), leading = { ModIconTile(it.icon) }) }
    }
}
