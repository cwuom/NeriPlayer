package moe.ouom.neriplayer.core.mod

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import java.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModAddition
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModPlaylistEdits
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModDialogField
import moe.ouom.neriplayer.mod.dialog.ModDialogItem
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 用户把歌放进模组音源的歌单。挑歌单和起名字都用模组弹窗的样子，返回要告诉用户的话，没有做成任何事时是 null
 *
 * [onCreated] 在加歌途中建好新歌单时调用，之后往里加歌失败了，它也已经在那里
 */
internal class ModPlaylistKeeper(
    private val context: Context, private val manager: ModManager, private val catalog: ModCatalog,
    val edits: ModPlaylistEdits, private val screen: AppModScreen, private val onCreated: suspend (modId: String) -> Unit = {}
) {
    private val strings: Resources get() = LanguageManager.applyLanguage(context).resources

    suspend fun add(modId: String, songs: List<SongItem>): String? = choose(find(modId))?.let { add(it, songs) }

    suspend fun add(playlist: ModPlaylist, songs: List<SongItem>): String = report(edits.add(playlist, songs), playlist.title)

    /** 起好名字才会新建，用户关掉窗口时返回 null */
    suspend fun addToNew(modId: String, songs: List<SongItem>): String? {
        val playlist = createFor(find(modId)) ?: return null
        onCreated(modId)
        return add(playlist, songs)
    }

    /** 用户能往里加歌的歌单 */
    suspend fun open(modId: String): List<ModPlaylist> = catalog.playlists(modId).filter(ModPlaylist::editable)

    suspend fun create(modId: String): String? =
        createFor(find(modId))?.let { strings.getString(CoreCommonR.string.mod_playlist_created, it.title) }

    suspend fun remove(playlist: ModPlaylist, songs: List<SongItem>): String {
        edits.remove(playlist, songs)
        return strings.getString(CoreCommonR.string.mod_playlist_removed, songs.size)
    }

    /** 返回改好以后的样子，用户关掉窗口或者什么也没改时是 null */
    suspend fun rename(playlist: ModPlaylist): ModPlaylist? {
        val mod = find(playlist.modId)
        val fields = listOf(
            text(TITLE, CoreCommonR.string.mod_playlist_name, playlist.title), text(ABOUT, CoreCommonR.string.mod_playlist_about, playlist.description)
        )
        val dialog = ModDialog(strings.getString(CoreCommonR.string.local_playlist_rename), fields = fields, owner = mod.manifest)
        val answer = screen.ask(mod.manifest.name, dialog) as? JsonObject ?: return null
        val changed = playlist.copy(title = answer.line(TITLE).ifEmpty { playlist.title }, description = answer.line(ABOUT))
        if (changed == playlist) return null
        edits.rename(playlist, changed.title, changed.description)
        return changed
    }

    suspend fun delete(playlist: ModPlaylist): String {
        edits.delete(playlist)
        return strings.getString(CoreCommonR.string.mod_playlist_deleted, playlist.title)
    }

    private fun text(key: String, @StringRes title: Int, value: String = "") =
        ModDialogField.Control(ModSetting(key, ModSettingType.Text, strings.getString(title), default = JsonPrimitive(value)))

    private fun JsonObject.line(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun find(modId: String): InstalledMod = manager.find(modId) ?: throw IOException("mod is not installed")

    private suspend fun choose(mod: InstalledMod): ModPlaylist? {
        val playlists = open(mod.id)
        val fresh = strings.getString(CoreCommonR.string.playlist_create)
        val items = playlists.mapIndexed { index, playlist ->
            val count = playlist.songCount?.let { strings.getQuantityString(R.plurals.explore_song_count, it, it) }
            ModDialogItem(playlist.title, count.orEmpty(), JsonPrimitive(index))
        }
        val offered = if (edits.canCreate(mod)) listOf(ModDialogItem(fresh, value = JsonPrimitive(NEW))) + items else items
        if (offered.isEmpty()) throw IOException("there is no playlist to add to")
        val dialog = ModDialog(strings.getString(CoreCommonR.string.playlist_add_to), items = offered, owner = mod.manifest)
        val index = (screen.ask(mod.manifest.name, dialog) as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return null
        return if (index == NEW) createFor(mod)?.also { onCreated(mod.id) } else playlists.getOrNull(index)
    }

    private suspend fun createFor(mod: InstalledMod): ModPlaylist? {
        val fields = listOf(text(TITLE, CoreCommonR.string.mod_playlist_name))
        val dialog = ModDialog(strings.getString(CoreCommonR.string.playlist_create), fields = fields, owner = mod.manifest)
        val answer = screen.ask(mod.manifest.name, dialog) as? JsonObject ?: return null
        val title = answer.line(TITLE).ifEmpty { return null }
        return edits.create(mod.id, title)
    }

    private fun report(result: ModAddition, title: String): String = when {
        result.missing.isEmpty() -> strings.getString(CoreCommonR.string.mod_playlist_added, result.added, title)
        result.added == 0 -> strings.getString(CoreCommonR.string.mod_playlist_not_found)
        else -> strings.getString(CoreCommonR.string.mod_playlist_added_some, result.added, result.missing.size)
    }

    private companion object {
        const val NEW = -1
        const val TITLE = "title"
        const val ABOUT = "description"
    }
}
