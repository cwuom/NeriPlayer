package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.platform.lyrics.matching.editableLyricMatchSourcePriority

/** YouTube 的歌自动找外部歌词时，从前往后试这些来源 */
internal val automaticYouTubeExternalLyricSourceOrder = listOf(
    EditableLyricMatchSource.KUGOU,
    EditableLyricMatchSource.CLOUD_MUSIC,
    EditableLyricMatchSource.QQ_MUSIC,
    EditableLyricMatchSource.LRCLIB
)

internal val automaticYouTubeExternalLyricSources = automaticYouTubeExternalLyricSourceOrder.toSet()

internal fun automaticExternalLyricMatchComparator(): Comparator<RankedEditableLyricMatch> {
    return compareByDescending<RankedEditableLyricMatch> {
        editableLyricMatchSourcePriority(it.candidate.source)
    }
        .thenByDescending { it.confidence.rank }
        .thenBy { it.durationDeltaMs ?: Long.MAX_VALUE }
        .thenByDescending { it.score }
        .thenBy { it.candidate.title }
}
