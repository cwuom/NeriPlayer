package moe.ouom.neriplayer.data.sync.merge.song

import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.hasSyncLyricText
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.sync.identity.identity
import moe.ouom.neriplayer.data.sync.policy.withoutLocalPath

/**
 * 旧歌词候选没有可靠的先后关系，只能去掉对合并结果完全等价的重复项。
 *
 * 等价以归一化后的完整歌词状态为准，包括来源和匹配歌曲，因为它们也参与同版本裁决；
 * 歌名、歌手、添加时间等展示字段不影响歌词，不再让同一份全文反复累积。
 */
internal object SyncLyricCandidates {
    private const val LEGACY_REVISION = 1L

    private data class Key(val identity: String, val state: List<String?>)

    fun record(song: SyncSong): SyncSong = SyncSong(
        id = song.id, album = song.album, mediaUri = song.mediaUri,
        channelId = song.channelId, audioId = song.audioId, subAudioId = song.subAudioId,
        matchedLyric = song.matchedLyric, matchedTranslatedLyric = song.matchedTranslatedLyric,
        matchedRomanizedLyric = song.matchedRomanizedLyric, matchedLyricSource = song.matchedLyricSource,
        matchedSongId = song.matchedSongId, originalLyric = song.originalLyric,
        originalTranslatedLyric = song.originalTranslatedLyric, originalRomanizedLyric = song.originalRomanizedLyric,
        lyricSyncEdited = null, lyricSyncRevision = 0L
    )

    /** 登记表里由旧歌词归一化而来的条目仍完整保存全文，账本不必再存一份 */
    fun compact(candidates: Sequence<SyncSong>, registry: Iterable<SyncSong> = emptyList()): List<SyncSong> {
        val seen = registry.filter(::holdsLegacyState).mapTo(HashSet(), ::storedKey)
        return candidates.mapNotNull { it.withoutLocalPath() }.filter { seen.add(candidateKey(it)) }.map(::record).toList()
    }

    /** 登记表条目即将被替换时，把它保存的旧全文交还账本，否则这份文本会随登记表一起消失 */
    fun displaced(before: Iterable<SyncSong>, after: Iterable<SyncSong>): List<SyncSong> {
        val retained = after.filter(::holdsLegacyState).mapTo(HashSet(), ::storedKey)
        return before.filter { holdsLegacyState(it) && storedKey(it) !in retained }.map(::record)
    }

    private fun holdsLegacyState(song: SyncSong): Boolean =
        song.lyricSyncEdited == true && song.lyricSyncRevision == LEGACY_REVISION && song.hasSyncLyricText()

    /** 来源未知的候选先按旧歌词规则补全，再与其他记录比较 */
    private fun candidateKey(song: SyncSong): Key =
        storedKey(SyncSongLyricMergePolicy.normalize(song.copy(lyricSyncEdited = null, lyricSyncRevision = 0L)))

    /** 登记表按实际保存的内容比较，空缺的字段可能是用户确认过的，不能当成可以补全 */
    private fun storedKey(song: SyncSong): Key = Key(song.identity().stableKey(), listOf(
        song.matchedLyric, song.matchedTranslatedLyric, song.matchedRomanizedLyric,
        song.originalLyric, song.originalTranslatedLyric, song.originalRomanizedLyric,
        song.matchedLyricSource, song.matchedSongId
    ))
}
