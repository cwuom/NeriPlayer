package moe.ouom.neriplayer.mod.source

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.ModManager

data class ModTargetPage(val items: List<ModTarget>, val hasMore: Boolean)

/** 平台账号里收藏的专辑和关注的歌手，以及在应用里收藏时告诉平台一声 */
class ModCollections(manager: ModManager) {
    private val calls = SourceCalls(manager)

    /** 能告诉平台时才返回 true。不能时收藏只留在应用里 */
    fun canSave(target: ModTarget): Boolean =
        target.kind.savable && calls.find(target.modId, "save")?.signedIn == true

    suspend fun save(target: ModTarget, saved: Boolean) {
        val mod = calls.find(target.modId, "save") ?: return
        calls.ask(mod, "save", WRITE_MILLIS) {
            put("target", target.describe())
            put("saved", saved)
        }
    }

    suspend fun albums(modId: String, page: Int): ModTargetPage = saved(modId, "savedAlbums", ModTargetKind.Album, page)

    suspend fun artists(modId: String, page: Int): ModTargetPage = saved(modId, "savedArtists", ModTargetKind.Artist, page)

    private suspend fun saved(modId: String, method: String, kind: ModTargetKind, page: Int): ModTargetPage {
        val mod = calls.find(modId, method) ?: return ModTargetPage(emptyList(), hasMore = false)
        val answer = calls.ask(mod, method) { put("page", page) }
        val items = listIn(answer, MAX_ITEMS).mapNotNull { ModTarget.read(mod, kind, it) }.distinctBy(ModTarget::id)
        return ModTargetPage(items, hasMore = items.isNotEmpty() && (answer as? JsonObject)?.flag("hasMore") == true)
    }

    private companion object {
        const val MAX_ITEMS = 1_000
    }
}
