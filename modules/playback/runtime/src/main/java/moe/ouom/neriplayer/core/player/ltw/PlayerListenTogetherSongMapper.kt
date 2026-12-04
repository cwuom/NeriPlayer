package moe.ouom.neriplayer.core.player.ltw

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.ltw.mapping.DefaultListenTogetherSongMapper
import moe.ouom.neriplayer.data.ltw.mapping.ListenTogetherSongMapper

object PlayerListenTogetherSongMapper : ListenTogetherSongMapper by DefaultListenTogetherSongMapper(
    isLocalSong = { LocalSongSupport.isLocalSong(it, null) },
    localAlbumIdentity = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
    resolvedStreamUrls = { PlayerManagerListenTogetherHost.currentListenTogetherShareableStreamUrls() }
)
