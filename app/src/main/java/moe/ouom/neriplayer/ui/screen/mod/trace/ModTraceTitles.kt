package moe.ouom.neriplayer.ui.screen.mod.trace

import androidx.annotation.StringRes
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.trace.ModTraces

/** 知道对着什么做的时候用 [named]，其余用 [plain] */
internal class ModTraceTitle(@param:StringRes val plain: Int, @param:StringRes val named: Int? = null)

/** 常见的几十种用自己的说法，这里没有的用接口大全里的说明，所以新增接口不改这里也看得懂 */
internal val MOD_TRACE_TITLES: Map<String, ModTraceTitle> = mapOf(
    ModTraces.FETCH to ModTraceTitle(CoreCommonR.string.mod_trace_fetch, CoreCommonR.string.mod_trace_fetch_of),
    ModTraces.REDIRECT to ModTraceTitle(CoreCommonR.string.mod_trace_fetch, CoreCommonR.string.mod_trace_redirect_of),
    ModTraces.MEDIA to ModTraceTitle(CoreCommonR.string.mod_trace_fetch, CoreCommonR.string.mod_trace_media_of),
    ModTraces.HOST to ModTraceTitle(CoreCommonR.string.mod_trace_fetch, CoreCommonR.string.mod_trace_host_of),

    "library.add" to ModTraceTitle(CoreCommonR.string.mod_trace_add, CoreCommonR.string.mod_trace_add_of),
    "library.remove" to ModTraceTitle(CoreCommonR.string.mod_trace_remove, CoreCommonR.string.mod_trace_remove_of),
    "library.create" to ModTraceTitle(CoreCommonR.string.mod_trace_create, CoreCommonR.string.mod_trace_create_of),
    "library.songs" to ModTraceTitle(CoreCommonR.string.mod_trace_songs, CoreCommonR.string.mod_trace_songs_of),
    "library.playlists" to ModTraceTitle(CoreCommonR.string.mod_trace_playlists),
    "library.setFavorite" to ModTraceTitle(CoreCommonR.string.mod_trace_favorite, CoreCommonR.string.mod_trace_favorite_of),
    "library.isFavorite" to ModTraceTitle(CoreCommonR.string.mod_trace_favorite_check, CoreCommonR.string.mod_trace_favorite_check_of),
    "platform.add" to ModTraceTitle(CoreCommonR.string.mod_trace_add, CoreCommonR.string.mod_trace_add_of),
    "platform.remove" to ModTraceTitle(CoreCommonR.string.mod_trace_remove, CoreCommonR.string.mod_trace_remove_of),
    "platform.create" to ModTraceTitle(CoreCommonR.string.mod_trace_create, CoreCommonR.string.mod_trace_create_of),
    "platform.songs" to ModTraceTitle(CoreCommonR.string.mod_trace_songs, CoreCommonR.string.mod_trace_songs_of),
    "platform.playlists" to ModTraceTitle(CoreCommonR.string.mod_trace_playlists),
    "platform.setLiked" to ModTraceTitle(CoreCommonR.string.mod_trace_like, CoreCommonR.string.mod_trace_like_of),
    "platform.list" to ModTraceTitle(CoreCommonR.string.mod_trace_platforms),
    "platform.search" to ModTraceTitle(CoreCommonR.string.mod_trace_platform_search),
    "platform.match" to ModTraceTitle(CoreCommonR.string.mod_trace_platform_match, CoreCommonR.string.mod_trace_platform_match_of),
    "songs.closest" to ModTraceTitle(CoreCommonR.string.mod_trace_closest),

    "player.current" to ModTraceTitle(CoreCommonR.string.mod_trace_current),
    "player.queue" to ModTraceTitle(CoreCommonR.string.mod_trace_queue),
    "player.lyrics" to ModTraceTitle(CoreCommonR.string.mod_trace_lyrics),
    "storage.get" to ModTraceTitle(CoreCommonR.string.mod_trace_storage_get),
    "storage.set" to ModTraceTitle(CoreCommonR.string.mod_trace_storage_set),
    "storage.remove" to ModTraceTitle(CoreCommonR.string.mod_trace_storage_remove),
    "storage.keys" to ModTraceTitle(CoreCommonR.string.mod_trace_storage_keys),
    "account.session" to ModTraceTitle(CoreCommonR.string.mod_trace_account_session),
    "account.save" to ModTraceTitle(CoreCommonR.string.mod_trace_account_save),
    "account.state" to ModTraceTitle(CoreCommonR.string.mod_trace_account_state),
    "account.expire" to ModTraceTitle(CoreCommonR.string.mod_trace_account_expire),
    "ui.homeSections" to ModTraceTitle(CoreCommonR.string.mod_trace_home_sections),
    "ui.toast" to ModTraceTitle(CoreCommonR.string.mod_trace_toast),
    "ui.snackbar" to ModTraceTitle(CoreCommonR.string.mod_trace_toast),
    "ui.dialog" to ModTraceTitle(CoreCommonR.string.mod_trace_dialog),
    "ui.copy" to ModTraceTitle(CoreCommonR.string.mod_trace_copy),
    "ui.open" to ModTraceTitle(CoreCommonR.string.mod_trace_open, CoreCommonR.string.mod_trace_open_of),
    "ui.share" to ModTraceTitle(CoreCommonR.string.mod_trace_share),

    "source.search" to ModTraceTitle(CoreCommonR.string.mod_trace_source_search),
    "source.url" to ModTraceTitle(CoreCommonR.string.mod_trace_source_url, CoreCommonR.string.mod_trace_source_url_of),
    "source.lyric" to ModTraceTitle(CoreCommonR.string.mod_trace_source_lyric, CoreCommonR.string.mod_trace_source_lyric_of),
    "source.like" to ModTraceTitle(CoreCommonR.string.mod_trace_like, CoreCommonR.string.mod_trace_like_of),

    ModTraces.INSTALLED to ModTraceTitle(CoreCommonR.string.mod_trace_installed, CoreCommonR.string.mod_trace_installed_of),
    ModTraces.UPDATED to ModTraceTitle(CoreCommonR.string.mod_trace_updated, CoreCommonR.string.mod_trace_updated_of),
    ModTraces.ENABLED to ModTraceTitle(CoreCommonR.string.mod_trace_enabled),
    ModTraces.DISABLED to ModTraceTitle(CoreCommonR.string.mod_trace_disabled),
    ModTraces.HALTED to ModTraceTitle(CoreCommonR.string.mod_trace_halted),
    ModTraces.SIGNED_IN to ModTraceTitle(CoreCommonR.string.mod_trace_signed_in),
    ModTraces.SIGNED_OUT to ModTraceTitle(CoreCommonR.string.mod_trace_signed_out)
)

/** 开关类的操作关掉时的说法 */
internal val MOD_TRACE_UNDONE: Map<String, ModTraceTitle> = mapOf(
    "library.setFavorite" to ModTraceTitle(CoreCommonR.string.mod_trace_unfavorite, CoreCommonR.string.mod_trace_unfavorite_of),
    "platform.setLiked" to ModTraceTitle(CoreCommonR.string.mod_trace_unlike, CoreCommonR.string.mod_trace_unlike_of),
    "source.like" to ModTraceTitle(CoreCommonR.string.mod_trace_unlike, CoreCommonR.string.mod_trace_unlike_of)
)

/** 向脚本暴露的名字和请求里的名字不一样的几个 */
internal val MOD_TRACE_MANUAL_NAMES: Map<String, String> = mapOf(
    "player.repeat" to "player.setRepeat", "player.shuffle" to "player.setShuffle", "player.speed" to "player.setSpeed"
)
