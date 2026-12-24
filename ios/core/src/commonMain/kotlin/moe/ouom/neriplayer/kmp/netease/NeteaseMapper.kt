package moe.ouom.neriplayer.kmp.netease

import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.model.albumPosition
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.asText
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.items
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string

/** 新旧接口的字段名不同：ar/al/dt 是新接口，artists/album/duration 是旧接口 */
internal fun JsonElement?.toNeteaseSong(): Song? {
    val id = long("id")?.takeIf { it > 0 } ?: return null
    val title = string("name") ?: return null
    val artists = (this["ar"] ?: this["artists"]).items().mapNotNull { artist ->
        artist.string("name")?.let { ArtistRef(id = (artist.long("id") ?: 0L).toString(), name = it) }
    }
    val album = this["al"] ?: this["album"]
    val subtitle = this["tns"].items().firstOrNull().asText()
        ?: this["alia"].items().firstOrNull().asText()
        ?: this["alias"].items().firstOrNull().asText()
    return Song(
        platform = Platform.NETEASE,
        id = id.toString(),
        title = title,
        artist = artists.joinToString(" / ") { it.name },
        album = album.string("name").orEmpty(),
        durationMs = long("dt") ?: long("duration") ?: 0L,
        coverUrl = httpsUrl(album.string("picUrl") ?: album.string("blurPicUrl")),
        artists = artists,
        albumId = album.long("id")?.takeIf { it > 0 }?.toString(),
        subtitle = subtitle,
        requiresMembership = int("fee") == 1,
        // 碟号有 `1`、`01` 和 `1/2` 几种写法
        albumPosition = albumPosition(string("cd")?.takeWhile { it.isDigit() }?.toIntOrNull(), int("no"))
    )
}

internal fun JsonElement?.toNeteasePlaylist(kind: CollectionKind = CollectionKind.PLAYLIST): CollectionRef? {
    val id = long("id")?.takeIf { it > 0 } ?: return null
    return CollectionRef(
        platform = Platform.NETEASE,
        kind = kind,
        id = id.toString(),
        title = string("name") ?: return null,
        subtitle = this["creator"].string("nickname") ?: string("updateFrequency") ?: string("copywriter").orEmpty(),
        coverUrl = httpsUrl(string("coverImgUrl") ?: string("picUrl")),
        trackCount = int("trackCount") ?: 0,
        playCount = long("playCount") ?: long("playcount") ?: 0L
    )
}

internal fun JsonElement?.toNeteaseAlbum(): CollectionRef? {
    val id = long("id")?.takeIf { it > 0 } ?: return null
    val artists = list("artists").mapNotNull { it.string("name") }
    return CollectionRef(
        platform = Platform.NETEASE,
        kind = CollectionKind.ALBUM,
        id = id.toString(),
        title = string("name") ?: return null,
        subtitle = artists.joinToString(" / ").ifEmpty { this["artist"].string("name").orEmpty() },
        coverUrl = httpsUrl(string("picUrl") ?: string("blurPicUrl")),
        trackCount = int("size") ?: 0
    )
}

internal fun JsonElement?.toNeteaseArtist(): CollectionRef? {
    val id = long("id")?.takeIf { it > 0 } ?: return null
    return CollectionRef(
        platform = Platform.NETEASE,
        kind = CollectionKind.ARTIST,
        id = id.toString(),
        title = string("name") ?: return null,
        subtitle = list("alias").firstOrNull().asText().orEmpty(),
        coverUrl = httpsUrl(string("img1v1Url") ?: string("avatar") ?: string("cover") ?: string("picUrl")),
        trackCount = int("musicSize") ?: 0
    )
}
