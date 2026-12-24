package moe.ouom.neriplayer.engine.curation

import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationFilter
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationItem
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationOptions
import moe.ouom.neriplayer.ui.screen.playlist.curation.areAllLocalCurationProposalsSelected
import moe.ouom.neriplayer.ui.screen.playlist.curation.estimateLocalCurationBytesDelta
import moe.ouom.neriplayer.ui.screen.playlist.curation.localCurationLyricPreview
import moe.ouom.neriplayer.ui.screen.playlist.curation.matches

/** 核对列表的四类，和安卓的 [LocalCurationFilter] 一一对应 */
enum class CurationGroup { ALL, READY, ATTENTION, SKIPPED }

/** 安卓只给自己模块用的规则，从这里转给 iOS */
object CurationRules {
    val defaults = LocalCurationOptions()

    fun groups(item: LocalCurationItem): Set<CurationGroup> =
        CurationGroup.entries.filterTo(HashSet()) { item.matches(LocalCurationFilter.valueOf(it.name)) }

    fun isAllSelected(items: List<LocalCurationItem>): Boolean = areAllLocalCurationProposalsSelected(items)
    fun bytesDelta(items: List<LocalCurationItem>): Long = estimateLocalCurationBytesDelta(items)
    fun preview(lyrics: String, lines: Int): List<String> = localCurationLyricPreview(lyrics, lines)
}
