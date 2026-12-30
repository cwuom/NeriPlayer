package moe.ouom.neriplayer.core.mod.source

import android.content.Context
import androidx.annotation.StringRes
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.roaming.NeteaseRoamingFailure
import moe.ouom.neriplayer.core.roaming.PlayerManagerRoamingPort
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModComments
import moe.ouom.neriplayer.mod.source.ModLikes
import moe.ouom.neriplayer.mod.source.ModLinks
import moe.ouom.neriplayer.mod.source.ModPlays
import moe.ouom.neriplayer.mod.source.ModRadio
import moe.ouom.neriplayer.mod.source.ModSync
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.syncs
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.viewmodel.mod.modActionFailure

/** 用户对模组平台上的内容做的事：收藏、分享、评论、连续播放，以及要不要同步到平台账号 */
class ModSourceActions internal constructor(private val context: Context, private val scope: CoroutineScope, private val manager: ModManager) {
    val links = ModLinks(manager)
    val collections = ModCollections(manager)
    val comments = ModComments(manager)
    val radio = ModRadio(manager)
    internal val plays = ModPlays(manager)
    internal val saves = ModSaves(collections, { FavoritePlaylistRepository.getInstance(context) }) { target, error ->
        failed(target.modId, "save", error, CoreCommonR.string.mod_save_failed)
    }
    private val likes = ModLikes(manager, AppFavorites(context)) { modId, error ->
        failed(modId, "like", error, CoreCommonR.string.mod_like_failed)
    }

    /** 用到电台时才创建 */
    internal val station: ModRadioStation by lazy {
        ModRadioStation(manager, radio, PlayerManagerRoamingPort, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { mode, failure, error ->
            val message = when (failure) {
                NeteaseRoamingFailure.EMPTY -> CoreCommonR.string.mod_radio_empty
                NeteaseRoamingFailure.ALL_DISLIKED -> CoreCommonR.string.mod_radio_disliked
                else -> CoreCommonR.string.mod_menu_failed
            }
            failed(mode.modId, "radio", error as? IOException ?: IOException(failure.name), message)
        }
    }

    /** 一直运行。没有音源打开同步时只看着模组列表 */
    internal suspend fun keepLikes(visible: Flow<Boolean>) = likes.keep(PlayerManager.currentSongFlow, visible)

    internal fun withSyncedLikes(): Set<String> = manager.mods.value.filter { it.syncs(ModSync.Likes) }.mapTo(HashSet()) { it.id }

    /** 模组给的网址。问不到或者等太久时返回 null，照样分享歌名 */
    internal suspend fun linkOf(target: ModTarget?): String? = try {
        target?.takeIf(links::canLink)?.let { withTimeoutOrNull(LINK_MILLIS) { links.link(it) } }
    } catch (error: IOException) {
        NPLogger.w(TAG, "link of ${target?.modId} failed", error)
        null
    }

    /** 离开页面以后也要做完，所以不跟着页面走 */
    internal fun save(target: ModTarget, saved: Boolean, tellPlatform: Boolean = true) = scope.launch {
        try {
            saves.set(target, saved, tellPlatform)
        } catch (error: IOException) {
            failed(target.modId, "save", error, AppR.string.media_follow_load_failed)
        }
    }

    internal fun tellSaved(target: ModTarget, saved: Boolean) = scope.launch {
        try {
            saves.tell(target, saved)
        } catch (error: IOException) {
            failed(target.modId, "save", error, CoreCommonR.string.mod_save_failed)
        }
    }

    private fun failed(modId: String, what: String, error: IOException, @StringRes message: Int) {
        NPLogger.w(TAG, "$what of $modId failed", error)
        manager.logs.append(modId, 'e', "$what failed: ${error.message.orEmpty()}")
        val mod = manager.find(modId) ?: return
        val name = mod.contributions.source?.name ?: mod.manifest.name
        modActionFailure(error, name, LanguageManager.applyLanguage(context).resources, message)?.let { AppFeedback.showToast(message = it) }
    }

    private companion object {
        const val TAG = "ModSourceActions"
        const val LINK_MILLIS = 5_000L
    }
}
