package moe.ouom.neriplayer.ui.viewmodel.tab

import moe.ouom.neriplayer.mod.source.ModLinked
import moe.ouom.neriplayer.mod.source.ModLinks

/** 内置平台都不认的链接问问模组。只交出链接本身，贴进来的其他文字不给它看 */
internal suspend fun openModLink(input: String, links: ModLinks): ExploreSearchResult? {
    val url = extractExploreHttpUrl(input) ?: return null
    return when (val found = links.open(url)) {
        null -> null
        is ModLinked.Track -> ExploreSearchResult.Song(found.song)
        is ModLinked.Collection -> ExploreSearchResult.ModCollection(found.target)
    }
}
