package moe.ouom.neriplayer.ui.pictures

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteasePlaylistSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteaseSongSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.LibraryUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary

/** 编出来的歌和歌单，长短名字都有，方便看出换行和截断 */
internal object TabSamples {
    private const val OPENED_AT = 1_767_225_600_000L

    val songs = listOf(
        "没有寄出的信" to "林夏",
        "清晨的第一班电车" to "海边的夏夜现场 / 一只弹琴的猫",
        "A Song With a Very Long Name That Does Not Fit Into One Line" to "Somebody and the Others",
        "晚风" to "南方小城",
        "Paper Boats" to "June Harbor",
        "雨停之后" to "林夏"
    ).mapIndexed { index, (name, artist) ->
        SongItem(
            id = index + 1L, name = name, artist = artist, album = "清晨的第一班电车", albumId = 1L,
            durationMs = 200_000L + index * 7_000L, coverUrl = null
        )
    }

    private val playlists = listOf("通勤路上", "一个人的深夜电台", "Songs for a Long Train Ride Through the Mountains", "雨天", "写代码时听", "老歌")
        .mapIndexed { index, name ->
            PlaylistSummary(id = index + 1L, name = name, picUrl = "", playCount = 1_200L * (index + 1), trackCount = 12 + index)
        }

    val opened = playlists.take(3).map { playlist ->
        UsageEntry(
            id = playlist.id, name = playlist.name, picUrl = null, trackCount = playlist.trackCount,
            source = "netease", lastOpened = OPENED_AT - playlist.id, openCount = 3
        )
    }

    val home = HomeUiState(
        homeSourceReady = true,
        playlistSections = listOf(
            HomeNeteasePlaylistSectionState(NeteaseHomePlaylistSource.PERSONALIZED, HomeSectionState(playlists))
        ),
        trendingSongSections = listOf(HomeNeteaseSongSectionState(NeteaseHomeSongSource.TOP_SOARING, HomeSectionState(songs))),
        radarSongSections = listOf(HomeNeteaseSongSectionState(NeteaseHomeSongSource.PERSONAL_RADAR, HomeSectionState(songs.reversed())))
    )

    val explore = ExploreUiState(playlists = playlists, browseSourceSettled = true)

    val library = LibraryUiState(
        localPlaylists = playlists.take(4).map { playlist ->
            LocalPlaylist(
                id = playlist.id, name = playlist.name, songs = songs.take(playlist.id.toInt()).toMutableList(), modifiedAt = OPENED_AT
            )
        },
        neteasePlaylists = playlists,
        neteaseLoggedIn = true
    )
}
