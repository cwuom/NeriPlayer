package moe.ouom.neriplayer.platform.playlistimport.link

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** 文本里认出的分享链接；[isSong] 为 true 的只代表一首歌 */
sealed interface PlaylistImportLink {
    val isSong: Boolean get() = false

    data class NeteasePlaylist(val id: Long) : PlaylistImportLink
    data class NeteaseAlbum(val id: Long) : PlaylistImportLink
    data class QQPlaylist(val id: Long) : PlaylistImportLink
    data class KugouSpecial(val id: Long) : PlaylistImportLink
    data class KugouCollection(val gcid: String) : PlaylistImportLink
    data class KugouGlobalCollection(val globalCollectionId: String) : PlaylistImportLink
    data class KugouCode(val code: String) : PlaylistImportLink
    data class KuwoPlaylist(val id: Long) : PlaylistImportLink
    data class BiliFavorite(val mediaId: Long) : PlaylistImportLink

    data class NeteaseSong(val id: Long) : PlaylistImportLink {
        override val isSong: Boolean get() = true
    }

    data class QQSong(val mid: String) : PlaylistImportLink {
        override val isSong: Boolean get() = true
    }

    /** [page] 是多 P 视频里分享的那一 P（从 1 数），第一 P 或没指定时为 null */
    data class BiliVideo(val bvid: String, val page: Int? = null) : PlaylistImportLink {
        override val isSong: Boolean get() = true
    }

    /** 短链要先跟随跳转才知道指向什么 */
    data class Short(val url: String) : PlaylistImportLink
}

private val importUrlRegex = Regex(
    """(?i)https?://[^\s<>"'\u3000\u200b，。；！、（）【】《》〉「」]+"""
)
private val importUrlTrailingNoise = charArrayOf(',', ';', '!', ')', ']', '.', '>', '}')
private val kugouCodeRegex = Regex("""(?i)(?:酷狗码|kugou\s*code)\s*[:：]?\s*(\d{4,20})""")
private val biliBvidRegex = Regex("""BV[0-9A-Za-z]{10}""")
private val biliMediaListRegex = Regex("""(?:/ml|[?&]fid=(?:ml)?|/medialist/(?:detail|play)/ml)(\d+)""")
private val kugouGcidRegex = Regex("""gcid_[0-9A-Za-z]+""")
private val kugouGlobalCollectionRegex = Regex("""collection_\d+_\d+_\d+_\d+""")
private val kugouSpecialPathRegex = Regex("""/special/single/(\d+)""")
private val qqPlaylistPathRegex = Regex("""/(?:playlist|playsquare)/(\d+)""")
private val qqSongPathRegex = Regex("""/songDetail/([0-9A-Za-z]+)""")
private val kuwoPlaylistPathRegex = Regex("""/playlist(?:_detail)?/(\d+)""")

/** 取出文本里的全部链接，去掉句末标点 */
fun extractPlaylistImportUrls(text: String): List<String> {
    return importUrlRegex.findAll(text)
        .map { it.value.trimEnd(*importUrlTrailingNoise) }
        .filter { it.length > "https://".length }
        .distinct()
        .toList()
}

/** 文本里的「酷狗码：12345」不是链接，单独识别 */
fun extractKugouCodes(text: String): List<PlaylistImportLink.KugouCode> {
    return kugouCodeRegex.findAll(text)
        .map { PlaylistImportLink.KugouCode(it.groupValues[1]) }
        .distinct()
        .toList()
}

fun recognizePlaylistImportLink(rawUrl: String): PlaylistImportLink? {
    val url = rawUrl.trim().replace("&amp;", "&")
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
    return when {
        host in importShortLinkHosts -> PlaylistImportLink.Short(url)
        host.isImportHostOf(IMPORT_HOST_NETEASE) -> recognizeNetease(uri)
        host.isImportHostOf(IMPORT_HOST_QQ) -> recognizeQQ(uri, url)
        host.isImportHostOf(IMPORT_HOST_KUGOU) -> recognizeKugou(uri, url)
        host.isImportHostOf(IMPORT_HOST_KUWO) -> recognizeKuwo(uri)
        host.isImportHostOf(IMPORT_HOST_BILI) -> recognizeBili(uri, url)
        else -> null
    }
}

private fun recognizeNetease(uri: URI): PlaylistImportLink? {
    val fragment = uri.rawFragment.orEmpty()
    val path = "${uri.path.orEmpty()}/${fragment.substringBefore('?')}".lowercase(Locale.US)
    val params = importQueryParameters(uri.rawQuery) +
        importQueryParameters(fragment.substringAfter('?', missingDelimiterValue = ""))
    val id = params["id"]?.toLongOrNull()?.takeIf { it > 0L }
        ?: Regex("""/(?:playlist|album|song)/(\d+)""").find(path)?.groupValues?.get(1)?.toLongOrNull()
        ?: return null
    return when {
        path.contains("/playlist") -> PlaylistImportLink.NeteasePlaylist(id)
        path.contains("/album") -> PlaylistImportLink.NeteaseAlbum(id)
        path.contains("/song") -> PlaylistImportLink.NeteaseSong(id)
        else -> null
    }
}

private fun recognizeQQ(uri: URI, url: String): PlaylistImportLink? {
    val path = uri.path.orEmpty()
    val params = importQueryParameters(uri.rawQuery)
    if (path.contains("/base/fcgi-bin/u")) return PlaylistImportLink.Short(url)
    qqPlaylistPathRegex.find(path)?.groupValues?.get(1)?.toLongOrNull()?.let {
        return PlaylistImportLink.QQPlaylist(it)
    }
    qqSongPathRegex.find(path)?.groupValues?.get(1)?.let { return PlaylistImportLink.QQSong(it) }
    params["songmid"]?.takeIf { it.isNotBlank() }?.let { return PlaylistImportLink.QQSong(it) }
    val id = params["id"]?.toLongOrNull()?.takeIf { it > 0L } ?: return null
    val lowerPath = path.lowercase(Locale.US)
    return if (lowerPath.contains("taoge") || lowerPath.contains("playlist")) {
        PlaylistImportLink.QQPlaylist(id)
    } else {
        null
    }
}

private fun recognizeKugou(uri: URI, url: String): PlaylistImportLink? {
    val params = importQueryParameters(uri.rawQuery)
    kugouGcidRegex.find(url)?.let { return PlaylistImportLink.KugouCollection(it.value) }
    val globalId = params["global_collection_id"] ?: params["global_specialid"]
    globalId?.let(kugouGlobalCollectionRegex::find)?.let {
        return PlaylistImportLink.KugouGlobalCollection(it.value)
    }
    kugouSpecialPathRegex.find(uri.path.orEmpty())?.groupValues?.get(1)?.toLongOrNull()?.let {
        return PlaylistImportLink.KugouSpecial(it)
    }
    params["specialid"]?.toLongOrNull()?.takeIf { it > 0L }?.let {
        return PlaylistImportLink.KugouSpecial(it)
    }
    return null
}

/** 酷狗短链落地页不一定把歌单号放在地址里，有时只能从页面内容里找 */
internal fun findKugouCollectionLink(text: String): PlaylistImportLink? {
    kugouGlobalCollectionRegex.find(text)?.let { return PlaylistImportLink.KugouGlobalCollection(it.value) }
    return kugouGcidRegex.find(text)?.let { PlaylistImportLink.KugouCollection(it.value) }
}

private fun recognizeKuwo(uri: URI): PlaylistImportLink? {
    val path = uri.path.orEmpty()
    val id = kuwoPlaylistPathRegex.find(path)?.groupValues?.get(1)?.toLongOrNull()
        ?: importQueryParameters(uri.rawQuery)["pid"]?.toLongOrNull()
    return id?.takeIf { it > 0L }?.let(PlaylistImportLink::KuwoPlaylist)
}

private fun recognizeBili(uri: URI, url: String): PlaylistImportLink? {
    biliBvidRegex.find(url)?.let { match ->
        val page = importQueryParameters(uri.rawQuery)["p"]?.toIntOrNull()?.takeIf { it > 1 }
        return PlaylistImportLink.BiliVideo(match.value, page)
    }
    val mediaId = biliMediaListRegex.find(url)?.groupValues?.get(1)?.toLongOrNull()
    return mediaId?.takeIf { it > 0L }?.let(PlaylistImportLink::BiliFavorite)
}

internal fun importQueryParameters(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrBlank()) return emptyMap()
    return rawQuery.split('&').mapNotNull { part ->
        val key = part.substringBefore('=').importUrlDecode().takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        key to part.substringAfter('=', missingDelimiterValue = "").importUrlDecode()
    }.toMap()
}

private fun String.importUrlDecode(): String {
    return runCatching { URLDecoder.decode(this, "UTF-8") }.getOrDefault(this)
}
