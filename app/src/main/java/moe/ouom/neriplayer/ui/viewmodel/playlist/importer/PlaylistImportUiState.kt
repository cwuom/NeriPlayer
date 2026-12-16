package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportDraft
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.platform.playlistimport.enrich.ImportTrackMetadata
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchConfidence
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource

internal enum class PlaylistImportStage {
    INPUT,

    /** 正在展开歌单分享链接 */
    RESOLVING,
    MATCHING,
    REVIEW,

    /** 正在补齐封面歌词并写入歌单 */
    IMPORTING,
    DONE
}

internal enum class PlaylistImportRowStatus { PENDING, MATCHED, UNCERTAIN, UNMATCHED }

/** 网易云和 B 站按当前选中的音源分，待确认的歌同时也算在它的音源里 */
internal enum class PlaylistImportFilter { ALL, NETEASE, BILIBILI, UNCERTAIN, UNMATCHED }

/** 界面只需要弹一次的提示 */
internal enum class PlaylistImportNotice {
    NOTHING_FOUND,
    LINKS_FAILED,
    NOTHING_SELECTED,
    NAME_RESERVED,
    SAVE_FAILED,
    PREVIEW_FAILED,
    PREVIEW_BLOCKED
}

internal data class PlaylistImportRow(
    val index: Int,
    val entry: PlaylistImportEntry,
    val pending: Boolean = true,
    val candidates: List<ImportMatchCandidate> = emptyList(),
    val selected: ImportMatchCandidate? = null,
    val included: Boolean = false,
    /** 给 B 站音源找到的规范歌名与封面，只影响显示和最终写入，不影响匹配 */
    val metadata: ImportTrackMetadata? = null
) {
    val status: PlaylistImportRowStatus
        get() = when {
            pending -> PlaylistImportRowStatus.PENDING
            selected == null -> PlaylistImportRowStatus.UNMATCHED
            selected.confidence == ImportMatchConfidence.LOW -> PlaylistImportRowStatus.UNCERTAIN
            else -> PlaylistImportRowStatus.MATCHED
        }

    val willImport: Boolean get() = included && selected != null

    /** 用户原本写的内容，匹配结果和它对不上时要摆出来给用户核对 */
    val sourceText: String
        get() = entry.raw.ifBlank { listOf(entry.title, entry.artist).filter { it.isNotBlank() }.joinToString(" - ") }

    val displayTitle: String
        get() = metadata?.title?.takeIf { it.isNotBlank() }
            ?: selected?.song?.name?.takeIf { it.isNotBlank() }
            ?: entry.title.ifBlank { sourceText }

    val displayArtist: String
        get() = metadata?.artist?.takeIf { it.isNotBlank() }
            ?: selected?.song?.artist?.takeIf { it.isNotBlank() }
            ?: entry.artist

    val coverUrl: String?
        get() = metadata?.coverUrl?.takeIf { it.isNotBlank() } ?: selected?.song?.coverUrl?.takeIf { it.isNotBlank() }
}

internal data class PlaylistImportProgress(val done: Int = 0, val total: Int = 0) {
    val fraction: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
}

internal data class PlaylistImportSummary(
    val total: Int = 0,
    val pending: Int = 0,
    val matched: Int = 0,
    val uncertain: Int = 0,
    val unmatched: Int = 0,
    /** 找到了音源的歌曲按来源计数，不管有没有勾选 */
    val neteaseFound: Int = 0,
    val bilibiliFound: Int = 0,
    /** 当前勾选、会被写入歌单的数量，以及其中两个来源各占多少 */
    val selected: Int = 0,
    val selectedNetease: Int = 0,
    val selectedBilibili: Int = 0
)

internal data class PlaylistImportResult(
    val playlistId: Long,
    val playlistName: String,
    /** true 表示追加到了已有的同名歌单 */
    val appended: Boolean,
    val requestedCount: Int,
    /** 以下几项都只数实际写进歌单的歌；歌单里原本就有的不会被改动，不计入 */
    val addedCount: Int,
    val neteaseCount: Int,
    val bilibiliCount: Int,
    val lyricCount: Int
) {
    val skippedCount: Int get() = (requestedCount - addedCount).coerceAtLeast(0)
}

internal data class PlaylistImportUiState(
    val stage: PlaylistImportStage = PlaylistImportStage.INPUT,
    val text: String = "",
    val order: PlaylistImportOrder = PlaylistImportOrder.AUTO,
    val draft: PlaylistImportDraft = PlaylistImportDraft.Empty,
    val parsing: Boolean = false,
    /** 用户说了第一行是歌而不是歌单名；只对当前这段文本有效 */
    val firstLineIsSong: Boolean = false,
    val playlistName: String = "",
    /** 已经有同名歌单时不新建，直接追加 */
    val appendsToExisting: Boolean = false,
    val rows: List<PlaylistImportRow> = emptyList(),
    val progress: PlaylistImportProgress = PlaylistImportProgress(),
    val filter: PlaylistImportFilter = PlaylistImportFilter.ALL,
    val failedLinkCount: Int = 0,
    /** 链接里声明有、但平台没给全的歌曲数 */
    val missingRemoteCount: Int = 0,
    /** 链接展开后总数超过上限、排在后面没能进核对列表的歌曲数 */
    val truncatedLinkCount: Int = 0,
    /** 网易云搜索失败、只能靠 B 站匹配的歌曲数 */
    val neteaseUnavailableCount: Int = 0,
    val fetchLyrics: Boolean = true,
    /** 已经开始往歌单里写，这一步不能取消 */
    val committing: Boolean = false,
    val result: PlaylistImportResult? = null
) {
    val canStart: Boolean get() = stage == PlaylistImportStage.INPUT && !draft.isEmpty
}

internal fun summarizeImportRows(rows: List<PlaylistImportRow>): PlaylistImportSummary {
    var pending = 0
    var matched = 0
    var uncertain = 0
    var unmatched = 0
    var neteaseFound = 0
    var bilibiliFound = 0
    var selected = 0
    var selectedNetease = 0
    var selectedBilibili = 0
    for (row in rows) {
        when (row.status) {
            PlaylistImportRowStatus.PENDING -> pending++
            PlaylistImportRowStatus.MATCHED -> matched++
            PlaylistImportRowStatus.UNCERTAIN -> uncertain++
            PlaylistImportRowStatus.UNMATCHED -> unmatched++
        }
        val source = row.selected?.source ?: continue
        val isNetease = source == ImportMatchSource.NETEASE
        if (isNetease) neteaseFound++ else bilibiliFound++
        if (row.included) {
            selected++
            if (isNetease) selectedNetease++ else selectedBilibili++
        }
    }
    return PlaylistImportSummary(
        total = rows.size,
        pending = pending,
        matched = matched,
        uncertain = uncertain,
        unmatched = unmatched,
        neteaseFound = neteaseFound,
        bilibiliFound = bilibiliFound,
        selected = selected,
        selectedNetease = selectedNetease,
        selectedBilibili = selectedBilibili
    )
}

internal fun PlaylistImportRow.matches(filter: PlaylistImportFilter): Boolean = when (filter) {
    PlaylistImportFilter.ALL -> true
    PlaylistImportFilter.NETEASE -> selected?.source == ImportMatchSource.NETEASE
    PlaylistImportFilter.BILIBILI -> selected?.source == ImportMatchSource.BILIBILI
    PlaylistImportFilter.UNCERTAIN -> status == PlaylistImportRowStatus.UNCERTAIN
    PlaylistImportFilter.UNMATCHED -> status == PlaylistImportRowStatus.UNMATCHED
}
