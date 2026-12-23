package moe.ouom.neriplayer.ui.component.comment

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.source.modCommentSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.platform.comments.resolveCommentSource

/** 去哪里看这首歌的评论，没有评论可看时返回 null。模组平台的歌由模组决定，其余的只看歌曲来自哪个平台 */
@Composable
internal fun rememberCommentSource(song: SongItem?): CommentSource? {
    val ref = remember(song) { song?.let(ModSongRef::from) }
    return if (song != null && ref != null) rememberModCommentSource(song, ref, AppContainer.mods)
    else remember(song) { resolveCommentSource(song) }
}

@Composable
private fun rememberModCommentSource(song: SongItem, ref: ModSongRef, mods: AppMods): CommentSource? {
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    return remember(installed, song) { modCommentSource(song, ref, mods.sources.comments) }
}
