package moe.ouom.neriplayer.core.mod

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModDialogItem
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 从一首歌能打开的歌手和专辑。两样都没有时不会有这个对象 */
internal class ModSongLinks(val modId: String, val artists: List<ModArtistLink>, val album: ModAlbum?)

/** 歌里存着编号，还要那个模组现在开着、画得出这一页，才算能打开 */
internal fun modSongLinks(mods: List<InstalledMod>, song: SongItem): ModSongLinks? {
    val info = song.modInfo ?: return null
    val modId = ModSongRef.from(song)?.modId ?: return null
    val source = mods.firstOrNull { it.id == modId && it.running && it.isGranted(ModPermission.Source) }?.contributions?.source ?: return null
    val artists = if (source.supports("artist")) info.artists else emptyList()
    val album = if (source.supports("album")) albumOf(modId, song, info) else null
    return if (artists.isEmpty() && album == null) null else ModSongLinks(modId, artists, album)
}

private fun albumOf(modId: String, song: SongItem, info: ModSongInfo): ModAlbum? = info.albumId?.let { id ->
    ModAlbum(modId, id, song.album.ifBlank { song.name }, song.artist, coverUrl = song.coverUrl)
}

/** 有几个歌手时先问是哪一个 */
internal fun AppMods.openArtist(links: ModSongLinks) = act(links.modId, "artist page") {
    val artist = links.artists.singleOrNull() ?: chooseArtist(links) ?: return@act
    openPage(links.modId, ModPageTarget(artist = ModArtist(links.modId, artist.id, artist.name).link()))
}

internal fun AppMods.openAlbum(links: ModSongLinks) {
    links.album?.let { openPage(links.modId, ModPageTarget(album = it.link())) }
}

private suspend fun AppMods.chooseArtist(links: ModSongLinks): ModArtistLink? {
    val mod = manager.find(links.modId) ?: return null
    val items = links.artists.mapIndexed { index, artist -> ModDialogItem(artist.name, value = JsonPrimitive(index)) }
    val dialog = ModDialog(screen.string(CoreCommonR.string.artist_choose_title), items = items, owner = mod.manifest)
    val index = (screen.ask(mod.manifest.name, dialog) as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return null
    return links.artists.getOrNull(index)
}
