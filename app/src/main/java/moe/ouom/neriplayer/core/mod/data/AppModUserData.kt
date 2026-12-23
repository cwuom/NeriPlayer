package moe.ouom.neriplayer.core.mod.data

import android.content.Context
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppModPlatform
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.broker.ModDialog
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.broker.data.ModConsent
import moe.ouom.neriplayer.mod.broker.data.ModConsentAction
import moe.ouom.neriplayer.mod.broker.data.ModConsentRequest
import moe.ouom.neriplayer.mod.broker.data.ModUserData

/** 只装配，不打开任何数据库和客户端，有模组来读才会用到 */
internal fun appModUserData(context: Context, screen: ModScreen, platforms: List<AppModPlatform>): ModUserData {
    val shelves = AppModShelves(platforms)
    return ModUserData(
        history = StatsModHistory(context) { AppContainer.playbackStatsRepo },
        downloads = AppModDownloads(context),
        playlists = LocalPlaylistEdits(context),
        saved = FavoriteModCollections({ FavoritePlaylistRepository.getInstance(context) }, shelves::origin),
        shelves = shelves,
        consent = AppModConsent(context, screen)
    )
}

/** 会删掉文件、歌单，或者要用流量的事。弹窗里的话都是应用写的 */
internal class AppModConsent(private val context: Context, private val screen: ModScreen) : ModConsent {
    override suspend fun ask(modName: String, request: ModConsentRequest): Boolean {
        val strings = LanguageManager.applyLanguage(context)
        val count = request.songCount
        val title = when (request.action) {
            ModConsentAction.DeletePlaylist -> strings.getString(CoreCommonR.string.mod_consent_delete_playlist, request.title)
            ModConsentAction.DeleteDownloads -> strings.getString(CoreCommonR.string.mod_consent_delete_downloads, count)
            ModConsentAction.StartDownloads -> strings.getString(CoreCommonR.string.mod_consent_start_downloads, count)
        }
        val note = when (request.action) {
            ModConsentAction.DeletePlaylist -> strings.getString(CoreCommonR.string.mod_consent_delete_playlist_note, count)
            ModConsentAction.DeleteDownloads -> strings.getString(CoreCommonR.string.mod_consent_delete_downloads_note)
            ModConsentAction.StartDownloads -> ""
        }
        val more = (request.songs.size - SHOWN_SONGS).takeIf { it > 0 }?.let { strings.getString(CoreCommonR.string.mod_consent_more, it) }
        val songs = (request.songs.take(SHOWN_SONGS).map(::nameOf) + listOfNotNull(more)).joinToString("\n")
        val confirm = strings.getString(
            if (request.action == ModConsentAction.StartDownloads) CoreCommonR.string.mod_consent_download else CoreCommonR.string.action_delete
        )
        val message = listOf(note, songs).filter(String::isNotEmpty).joinToString("\n\n")
        return screen.ask(modName, ModDialog(title, message, confirm = confirm)) != null
    }

    private fun nameOf(song: SongItem): String =
        listOf(song.customName ?: song.name, song.customArtist ?: song.artist).filter(String::isNotBlank).joinToString(" - ")

    private companion object {
        const val SHOWN_SONGS = 30
    }
}
