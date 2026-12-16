package moe.ouom.neriplayer.platform.playlistimport.link

import java.net.URI
import java.util.Locale

internal const val IMPORT_HOST_NETEASE = "music.163.com"
internal const val IMPORT_HOST_QQ = "y.qq.com"
internal const val IMPORT_HOST_KUGOU = "kugou.com"
internal const val IMPORT_HOST_KUWO = "kuwo.cn"
internal const val IMPORT_HOST_BILI = "bilibili.com"

internal val importShortLinkHosts = setOf(
    "163cn.tv",
    "163cn.com",
    "b23.tv",
    "bili2233.cn",
    "t.kugou.com",
    "t1.kugou.com"
)

/** 展开短链时允许经过的站点：几个平台自己的域名，加上它们的短链域名 */
private val importLinkDomains = listOf(
    IMPORT_HOST_NETEASE,
    IMPORT_HOST_QQ,
    IMPORT_HOST_KUGOU,
    IMPORT_HOST_KUWO,
    IMPORT_HOST_BILI
) + importShortLinkHosts

/** 各平台放封面图的域名。粘贴进来的 JSON 里的封面地址只认这些，别的站点一律不去请求 */
private val importCoverDomains = listOf(
    "music.126.net",
    "y.gtimg.cn",
    IMPORT_HOST_QQ,
    "qpic.cn",
    IMPORT_HOST_KUGOU,
    IMPORT_HOST_KUWO,
    "hdslb.com",
    "migu.cn"
)

/** 按域名的「段」比较：notkugou.com 不是 kugou.com 的子域名 */
internal fun String.isImportHostOf(domain: String): Boolean {
    val host = lowercase(Locale.US).trimEnd('.')
    return host == domain || host.endsWith(".$domain")
}

internal fun isPlaylistImportLinkHost(host: String): Boolean = importLinkDomains.any(host::isImportHostOf)

/** 文本里带的封面地址是不是某个音乐平台自己的图床 */
internal fun isTrustedImportCoverUrl(url: String): Boolean {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") return false
    if (uri.userInfo != null) return false
    val host = uri.host ?: return false
    return importCoverDomains.any(host::isImportHostOf)
}
