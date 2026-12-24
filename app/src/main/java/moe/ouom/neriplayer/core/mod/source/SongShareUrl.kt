package moe.ouom.neriplayer.core.mod.source

import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.util.media.buildRemoteSongShareUrl

/** 分享一首歌时带上的网址。内置平台的由应用自己拼，模组平台的要问模组，都没有时返回 null */
internal suspend fun songShareUrl(song: SongItem, queue: List<SongItem>, mods: AppMods?): String? =
    buildRemoteSongShareUrl(song, queue) ?: mods?.sources?.linkOf(ModTarget.of(song))
